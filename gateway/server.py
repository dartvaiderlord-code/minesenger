"""HTTP gateway for a dedicated vanilla Minecraft Java 1.16.5 server."""

import argparse
from collections import deque
import hmac
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import ipaddress
import json
import os
from pathlib import Path
import re
import ssl
import subprocess
import threading
import unicodedata
from urllib.parse import parse_qs, urlsplit
from uuid import uuid4


READY = re.compile(r'\[Server thread/INFO\]: Done \([^)]*\)!')
LOG = re.compile(r'\[Server thread/INFO\]: (.*)$')
LAN_RANGES = tuple(map(ipaddress.ip_network, (
    '10.0.0.0/8', '172.16.0.0/12', '192.168.0.0/16', '127.0.0.0/8',
)))


class Unavailable(Exception):
    pass


class Busy(Unavailable):
    pass


def clean(value, limit):
    if not isinstance(value, str):
        raise ValueError()
    value = value.strip()
    if not 1 <= len(value) <= limit or any(
        unicodedata.category(char) in ('Cc', 'Cf', 'Cs', 'Zl', 'Zp') or char == '§'
        for char in value
    ):
        raise ValueError()
    return value


def snbt(value):
    return '"' + value.replace('\\', '\\\\').replace('"', '\\"') + '"'


class Minecraft:
    def __init__(self, process, position):
        self.process = process
        self.position = ' '.join(map(str, position))
        self.epoch = uuid4().hex
        self.messages = deque(maxlen=200)
        self.sequence = 0
        self.condition = threading.Condition()
        self.send_lock = threading.Lock()
        self.ready = False
        self.expected = None
        self.confirmed = False
        threading.Thread(target=self.read_console, daemon=True).start()

    def read_console(self):
        for line in self.process.stdout:
            print(line, end='', flush=True)
            with self.condition:
                if READY.search(line):
                    self.ready = True
                entry = LOG.search(line.rstrip('\r\n'))
                if entry and entry[1] == self.expected:
                    self.confirmed = True
                self.condition.notify_all()
        with self.condition:
            self.ready = False
            self.condition.notify_all()

    def command(self, command):
        try:
            self.process.stdin.write(command + '\n')
            self.process.stdin.flush()
        except (BrokenPipeError, OSError) as error:
            raise Unavailable() from error

    def snapshot(self, epoch, after):
        with self.condition:
            if not self.ready:
                raise Unavailable()
            if epoch != self.epoch:
                after = 0
            return {'epoch': self.epoch, 'messages': [
                message for message in self.messages if message['id'] > after
            ]}

    def publish(self, name, body):
        if not self.send_lock.acquire(blocking=False):
            raise Busy()
        try:
            return self._publish(name, body)
        finally:
            self.send_lock.release()

    def _publish(self, name, body):
        # /say expands target selectors for command blocks. A word joiner
        # between @ and the selector letter keeps player text literal.
        chat = re.sub(r'@(?=[pares])', '@\u2060', f'{name} › {body}')
        # A short request ID distinguishes acknowledgments even on retries.
        label = 'Minesenger ' + uuid4().hex[:12]
        command = 'say ' + chat
        custom_name = snbt(json.dumps({'text': label}, ensure_ascii=False))
        stored_command = snbt(command)
        block_data = '{Command:' + stored_command + ',CustomName:' + custom_name + ',auto:1b}'
        block = 'minecraft:command_block'
        location = self.position
        create = (
            f'execute if block {location} minecraft:air run '
            f'setblock {location} {block}{block_data}'
        )
        remove = (
            f'execute if block {location} {block} '
            f'if data block {location} {{Command:{stored_command}}} '
            f'run setblock {location} minecraft:air'
        )
        with self.condition:
            if not self.ready:
                raise Unavailable()
            self.expected = f'[{label}] {chat}'
            self.confirmed = False
            try:
                self.command(create)
                self.condition.wait_for(lambda: self.confirmed or not self.ready, timeout=5)
                if not self.confirmed:
                    raise Unavailable()
                self.sequence += 1
                message = {'id': self.sequence, 'name': name, 'text': body}
                self.messages.append(message)
                return message
            finally:
                self.expected = None
                try:
                    self.command(remove)
                except Unavailable:
                    # The process can exit after confirming a delivery.
                    pass


def handler(minecraft, token):
    expected = ('Bearer ' + token).encode('ascii')

    class Handler(BaseHTTPRequestHandler):
        def setup(self):
            self.request.settimeout(12)
            super().setup()

        def log_message(self, format, *args):
            pass

        def reply(self, status, payload):
            content = json.dumps(payload, ensure_ascii=False).encode('utf-8')
            self.send_response(status)
            self.send_header('Content-Type', 'application/json; charset=utf-8')
            self.send_header('Content-Length', str(len(content)))
            self.send_header('Cache-Control', 'no-store')
            self.end_headers()
            self.wfile.write(content)

        def authorized(self):
            credential = self.headers.get('Authorization', '').encode('utf-8')
            if hmac.compare_digest(credential, expected):
                return True
            self.reply(401, {'error': 'unauthorized'})
            return False

        def do_GET(self):
            if not self.authorized():
                return
            target = urlsplit(self.path)
            if target.path != '/v1/messages':
                self.reply(404, {'error': 'not_found'})
                return
            try:
                query = parse_qs(target.query, max_num_fields=4)
                after = int(query.get('after', ['0'])[0])
                if after < 0:
                    raise ValueError()
                result = minecraft.snapshot(query.get('epoch', [''])[0], after)
                self.reply(200, result)
            except ValueError:
                self.reply(400, {'error': 'invalid_cursor'})
            except Unavailable:
                self.reply(503, {'error': 'server_unavailable'})

        def do_POST(self):
            if not self.authorized():
                return
            if self.path != '/v1/messages':
                self.reply(404, {'error': 'not_found'})
                return
            try:
                length = int(self.headers.get('Content-Length', '0'))
                if self.headers.get('Transfer-Encoding') or not 0 < length <= 4096:
                    raise ValueError()
                request = json.loads(self.rfile.read(length).decode('utf-8'))
                if not isinstance(request, dict):
                    raise ValueError()
                name = clean(request.get('name'), 24)
                body = clean(request.get('text'), 240)
                result = minecraft.publish(name, body)
                self.reply(201, result)
            except (ValueError, RecursionError):
                self.reply(400, {'error': 'invalid_message'})
            except Busy:
                self.reply(429, {'error': 'busy'})
            except Unavailable:
                self.reply(503, {'error': 'command_block_unavailable'})

    return Handler


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--jar', type=Path, required=True)
    parser.add_argument('--world-dir', type=Path, required=True)
    parser.add_argument('--block', type=int, nargs=3, required=True, metavar=('X', 'Y', 'Z'))
    parser.add_argument('--bind', default='127.0.0.1')
    parser.add_argument('--port', type=int, default=8765)
    parser.add_argument('--java', default='java')
    parser.add_argument('--memory', default='2G')
    parser.add_argument('--allow-lan-http', action='store_true')
    parser.add_argument('--cert', type=Path)
    parser.add_argument('--key', type=Path)
    args = parser.parse_args()
    token = os.environ.get('MINESENGER_TOKEN', '')
    if not re.fullmatch(r'[A-Za-z0-9_-]{32,128}', token):
        parser.error('set MINESENGER_TOKEN to 32–128 URL-safe characters')
    if bool(args.cert) != bool(args.key):
        parser.error('--cert and --key must be used together')
    try:
        address = ipaddress.IPv4Address(args.bind)
    except ipaddress.AddressValueError:
        parser.error('--bind must be an IPv4 address')
    if not args.cert and not address.is_loopback and (
        not args.allow_lan_http or not any(address in network for network in LAN_RANGES)
    ):
        parser.error('use TLS or explicitly bind HTTP to a private LAN address')
    if not 0 <= args.block[1] < 256:
        parser.error('Y must be between 0 and 255 for Minecraft 1.16.5')

    # Bind before launching Java so an occupied HTTP port cannot orphan the server.
    logging_config = Path(__file__).resolve().with_name("logging.xml")
    server = ThreadingHTTPServer((args.bind, args.port), BaseHTTPRequestHandler)
    with server:
        if args.cert:
            context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
            context.load_cert_chain(args.cert, args.key)
            server.socket = context.wrap_socket(server.socket, server_side=True, do_handshake_on_connect=False)
        process = subprocess.Popen(
            [args.java, f'-Xmx{args.memory}', '-Dfile.encoding=UTF-8',
             f'-Dlog4j.configurationFile={logging_config}', '-jar',
             str(args.jar.resolve()), 'nogui'],
            cwd=args.world_dir, stdin=subprocess.PIPE, stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT, encoding='utf-8', errors='replace', bufsize=1,
            env={key: value for key, value in os.environ.items() if key != 'MINESENGER_TOKEN'},
        )
        minecraft = Minecraft(process, args.block)
        server.RequestHandlerClass = handler(minecraft, token)
        print(f'Minesenger listening on {args.bind}:{args.port}', flush=True)
        try:
            server.serve_forever()
        except KeyboardInterrupt:
            pass
        finally:
            server.server_close()
            if process.poll() is None:
                try:
                    minecraft.command('stop')
                    process.wait(timeout=20)
                except (Unavailable, subprocess.TimeoutExpired):
                    process.terminate()
                    process.wait()


if __name__ == '__main__':
    main()

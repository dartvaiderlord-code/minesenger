import json
import os
from pathlib import Path
import queue
import re
import subprocess
import tempfile
import threading
import unittest
from urllib.error import HTTPError
from urllib.request import Request, urlopen

from gateway.server import Minecraft, ThreadingHTTPServer, handler


TOKEN = 'a' * 48


class Console:
    """Models the Java console boundary. Use VANILLA_JAR to test the real block."""

    def __init__(self):
        self.stdin = self
        self.stdout = self
        self.lines = queue.Queue()
        self.commands = []
        self.lines.put('[00:00:00] [Server thread/INFO]: Done (0.1s)! For help, type "help"\n')

    def __iter__(self):
        return iter(self.lines.get, None)

    def write(self, line):
        self.commands.append(line)
        if ' minecraft:command_block{Command:' in line:
            label = re.search(r'Minesenger [0-9a-f]{12}', line)[0]
            encoded = line.split('{Command:', 1)[1].split(',CustomName:', 1)[0]
            say = json.loads(encoded)
            self.lines.put(f'[00:00:00] [Server thread/INFO]: [{label}] {say[4:]}\n')

    def flush(self):
        pass


class GatewayTest(unittest.TestCase):
    def start_http(self, console):
        self.minecraft = Minecraft(console, (0, 250, 0))
        with self.minecraft.condition:
            self.assertTrue(self.minecraft.condition.wait_for(lambda: self.minecraft.ready, 90))
        server = ThreadingHTTPServer(('127.0.0.1', 0), handler(self.minecraft, TOKEN))
        self.addCleanup(server.server_close)
        thread = threading.Thread(target=server.serve_forever, daemon=True)
        thread.start()
        self.addCleanup(thread.join, 5)
        self.addCleanup(server.shutdown)
        self.url = f'http://127.0.0.1:{server.server_port}/v1/messages'

    def request(self, query='', message=None, token=TOKEN):
        data = None if message is None else json.dumps(message).encode('utf-8')
        request = Request(self.url + query, data, headers={'Authorization': f'Bearer {token}'})
        try:
            response = urlopen(request, timeout=10)
        except HTTPError as error:
            response = error
        with response:
            return response.code, json.load(response)

    def exercise_chat(self):
        self.assertEqual(self.request(token='invalid')[0], 401)
        self.assertEqual(self.request('?after=-1')[0], 400)
        self.assertEqual(self.request(message={'name': 'Алекс', 'text': 'a\nstop'})[0], 400)
        code, first = self.request()
        self.assertEqual(code, 200)
        self.assertEqual(first['messages'], [])
        message = {'name': 'Алекс', 'text': 'Привет! "Кавычки" \\ @a 🧱'}
        code, posted = self.request(message=message)
        self.assertEqual((code, posted), (201, dict(message, id=1)))
        code, history = self.request()
        self.assertEqual((code, history['messages']), (200, [posted]))
        query = '?epoch=' + history['epoch'] + '&after=1'
        self.assertEqual(self.request(query)[1]['messages'], [])
        self.assertEqual(self.request('?epoch=stale&after=500')[1]['messages'], [posted])
        code, posted_again = self.request(message=message)
        self.assertEqual((code, posted_again), (201, dict(message, id=2)))
        self.assertEqual(self.request(query)[1]['messages'], [posted_again])

    def test_http_and_console_round_trip(self):
        console = Console()
        self.addCleanup(console.lines.put, None)
        self.start_http(console)
        self.exercise_chat()
        self.assertEqual(len(console.commands), 4)
        create, remove = console.commands[:2]
        self.assertIn('@\u2060a', create)
        self.assertIn('if data block 0 250 0', remove)

    @unittest.skipUnless(os.environ.get('VANILLA_JAR'), 'set VANILLA_JAR for the real server')
    def test_real_vanilla_command_block(self):
        with tempfile.TemporaryDirectory() as directory:
            world = Path(directory)
            (world / 'eula.txt').write_text('eula=true\n')
            (world / 'server.properties').write_text(
                'enable-command-block=true\ngamemode=creative\nserver-port=0\nlevel-type=flat\n'
            )
            config = Path(__file__).with_name('logging.xml').resolve()
            process = subprocess.Popen(
                [os.environ.get('VANILLA_JAVA', 'java'), '-Xmx1G', '-Dfile.encoding=UTF-8', f'-Dlog4j.configurationFile={config}',
                 '-jar', str(Path(os.environ['VANILLA_JAR']).resolve()), 'nogui'],
                cwd=world, stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                stderr=subprocess.STDOUT, encoding='utf-8', bufsize=1,
            )
            try:
                self.start_http(process)
                self.minecraft.command('forceload add 0 0')
                self.exercise_chat()
            finally:
                try:
                    if process.poll() is None:
                        process.stdin.write('stop\n')
                        process.stdin.flush()
                    process.wait(timeout=20)
                except (BrokenPipeError, subprocess.TimeoutExpired):
                    process.kill()
                    process.wait()
                finally:
                    process.stdin.close()
                    process.stdout.close()


if __name__ == '__main__':
    unittest.main()

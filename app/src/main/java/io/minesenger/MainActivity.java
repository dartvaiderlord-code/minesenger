package io.minesenger;

import android.app.Activity;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity {
    private static final int INK = 0xff201b16;
    private static final int SOIL = 0xff31251d;
    private static final int PANEL = 0xff403329;
    private static final int LINE = 0xff675141;
    private static final int PAPER = 0xfff4e8d7;
    private static final int MUTED = 0xffcfb79f;
    private static final int GRASS = 0xffb9df8d;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService network = Executors.newSingleThreadExecutor();
    private final Runnable fetch = this::poll;
    private SharedPreferences preferences;
    private LinearLayout root;
    private LinearLayout feed;
    private ScrollView scroller;
    private TextView status;
    private TextView empty;
    private EditText composer;
    private Button send;
    private ChatApi api;
    private String name;
    private String epoch = "";
    private long cursor;
    private int generation;
    private boolean resumed;
    private boolean fetching;

    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
        }
        preferences = getSharedPreferences("connection", MODE_PRIVATE);
        showConnection();
        if (preferences.contains("server")) {
            connect(preferences.getString("server", ""), preferences.getString("name", ""),
                    preferences.getString("token", ""), false);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        schedule(0);
    }

    @Override
    protected void onPause() {
        resumed = false;
        ui.removeCallbacks(fetch);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        generation++;
        ui.removeCallbacksAndMessages(null);
        network.shutdownNow();
        super.onDestroy();
    }

    private int dp(float value) {
        return Math.round(getResources().getDisplayMetrics().density * value);
    }

    private GradientDrawable background(int fill, int border) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(fill);
        drawable.setStroke(dp(2), border);
        return drawable;
    }

    private LinearLayout column() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        return box;
    }

    private void prepare() {
        root = column();
        root.setBackgroundColor(SOIL);
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets bars = insets.getInsets(
                        WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout()
                        | WindowInsets.Type.ime());
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            }
            return insets;
        });
        root.setFitsSystemWindows(android.os.Build.VERSION.SDK_INT < 30);
        setContentView(root);
        root.requestApplyInsets();
    }

    private TextView text(String value, int size, int color) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        return view;
    }

    private TextView heading(String value, int size) {
        TextView view = text(value, size, PAPER);
        view.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        view.setLetterSpacing(0.025f);
        return view;
    }

    private Button button(String label, boolean primary) {
        Button button = new Button(this);
        button.setText(label);
        button.setAllCaps(false);
        button.setTextColor(primary ? INK : PAPER);
        button.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        button.setPadding(dp(14), dp(8), dp(14), dp(8));
        button.setMinimumHeight(dp(48));
        button.setMinHeight(dp(48));
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[]{-android.R.attr.state_enabled}, background(0xff817962, INK));
        states.addState(new int[]{android.R.attr.state_pressed}, background(
                primary ? 0xff83aa58 : LINE, INK));
        states.addState(new int[]{}, background(primary ? 0xffa8d474 : PANEL,
                primary ? 0xff54723a : LINE));
        button.setBackground(states);
        button.setElevation(dp(3));
        return button;
    }

    private EditText input(String hint, int type) {
        EditText field = new EditText(this);
        field.setTextSize(16);
        field.setTextColor(PAPER);
        field.setHintTextColor(MUTED);
        field.setHint(hint);
        field.setSingleLine(true);
        field.setInputType(type);
        field.setMinHeight(dp(48));
        field.setPadding(dp(12), dp(9), dp(12), dp(9));
        field.setBackground(background(INK, LINE));
        return field;
    }

    private void add(LinearLayout container, View item, int margin) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(margin);
        container.addView(item, params);
    }

    private void showConnection() {
        generation++;
        api = null;
        ui.removeCallbacks(fetch);
        fetching = false;
        prepare();
        ScrollView form = new ScrollView(this);
        form.setFillViewport(true);
        root.addView(form, new LinearLayout.LayoutParams(-1, -1));
        LinearLayout content = column();
        form.addView(content);
        content.addView(new SoilTexture(), new LinearLayout.LayoutParams(-1, dp(90)));
        LinearLayout panel = column();
        panel.setPadding(dp(22), dp(24), dp(22), dp(26));
        content.addView(panel, new LinearLayout.LayoutParams(-1, -2));
        ImageView icon = new ImageView(this);
        icon.setImageResource(io.minesenger.R.drawable.block);
        panel.addView(icon, new LinearLayout.LayoutParams(dp(48), dp(48)));
        add(panel, heading("Minesenger", 33), 12);
        add(panel, text("Текстовый чат · Minecraft Java 1.16.5", 15, MUTED), 5);
        EditText serverField = field(panel, "Адрес шлюза", "https://chat.example.org",
                "server", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        EditText nameField = field(panel, "Имя в чате", "До 24 символов",
                "name", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        EditText tokenField = field(panel, "Ключ доступа", "Ключ от владельца сервера",
                "token", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        status = text("", 14, 0xfff5b383);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        status.setVisibility(View.GONE);
        add(panel, status, 10);
        Button enter = button("Войти в чат", true);
        enter.setOnClickListener(view -> connect(serverField.getText().toString().trim(),
                nameField.getText().toString().trim(), tokenField.getText().toString().trim(), true));
        add(panel, enter, 20);
    }

    private EditText field(LinearLayout panel, String label, String hint, String key, int type) {
        EditText field = input(hint, type);
        field.setId(View.generateViewId());
        TextView title = text(label, 14, PAPER);
        title.setLabelFor(field.getId());
        add(panel, title, 16);
        field.setText(preferences.getString(key, ""));
        add(panel, field, 5);
        return field;
    }

    private void connect(String server, String username, String token, boolean manual) {
        ChatApi connection;
        try {
            connection = new ChatApi(server, token);
            if (!validText(username, 24)) {
                throw new IllegalArgumentException();
            }
        } catch (IllegalArgumentException error) {
            status.setText("Проверьте адрес шлюза, имя и ключ доступа.");
            status.setVisibility(View.VISIBLE);
            return;
        }
        if (manual) {
            View focus = getCurrentFocus();
            if (focus != null) {
                getSystemService(InputMethodManager.class)
                        .hideSoftInputFromWindow(focus.getWindowToken(), 0);
            }
            preferences.edit().putString("server", server).putString("name", username)
                    .putString("token", token).apply();
        }
        api = connection;
        name = username;
        epoch = "";
        cursor = 0;
        showChat();
        schedule(0);
    }

    private void showChat() {
        prepare();
        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setBackgroundColor(INK);
        header.setPadding(dp(14), dp(10), dp(14), dp(10));
        ImageView icon = new ImageView(this);
        icon.setImageResource(io.minesenger.R.drawable.block);
        header.addView(icon, new LinearLayout.LayoutParams(dp(42), dp(42)));
        LinearLayout title = column();
        title.setPadding(dp(9), 0, dp(4), 0);
        title.addView(heading("Общий чат", 20));
        status = text("Подключение…", 13, MUTED);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        title.addView(status);
        header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        Button settings = button("Сервер", false);
        settings.setOnClickListener(view -> showConnection());
        header.addView(settings, new LinearLayout.LayoutParams(-2, -2));
        root.addView(header, new LinearLayout.LayoutParams(-1, -2));
        root.addView(new SoilTexture(), new LinearLayout.LayoutParams(-1, dp(14)));

        scroller = new ScrollView(this);
        scroller.setFillViewport(true);
        feed = column();
        feed.setPadding(dp(14), dp(4), dp(14), dp(12));
        scroller.addView(feed);
        root.addView(scroller, new LinearLayout.LayoutParams(-1, 0, 1));
        empty = text("Сообщений пока нет", 16, MUTED);
        empty.setGravity(Gravity.CENTER);
        add(feed, empty, 28);

        LinearLayout footer = new LinearLayout(this);
        footer.setBackgroundColor(INK);
        footer.setGravity(Gravity.CENTER_VERTICAL);
        footer.setPadding(dp(12), dp(10), dp(12), dp(10));
        composer = input("Сообщение", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        composer.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEND);
        composer.setOnEditorActionListener((view, action, event) -> {
            if (action == android.view.inputmethod.EditorInfo.IME_ACTION_SEND) {
                sendMessage();
                return true;
            }
            return false;
        });
        footer.addView(composer, new LinearLayout.LayoutParams(0, -2, 1));
        send = button("Отправить", true);
        send.setContentDescription("Отправить сообщение");
        LinearLayout.LayoutParams sendParams = new LinearLayout.LayoutParams(-2, -2);
        sendParams.leftMargin = dp(8);
        footer.addView(send, sendParams);
        send.setOnClickListener(view -> sendMessage());
        send.setEnabled(false);
        root.addView(footer, new LinearLayout.LayoutParams(-1, -2));
    }

    private void schedule(long delay) {
        ui.removeCallbacks(fetch);
        if (api != null && resumed) {
            ui.postDelayed(fetch, delay);
        }
    }

    private void poll() {
        ChatApi connection = api;
        int request = generation;
        String currentEpoch = epoch;
        long after = cursor;
        if (connection == null || fetching) {
            return;
        }
        fetching = true;
        network.execute(() -> {
            try {
                JSONObject batch = connection.poll(currentEpoch, after);
                ui.post(() -> finishPoll(request, batch, null));
            } catch (Exception error) {
                ui.post(() -> finishPoll(request, null, error));
            }
        });
    }

    private void finishPoll(int request, JSONObject batch, Exception error) {
        if (request != generation) {
            return;
        }
        fetching = false;
        if (error == null) {
            try {
                updateFeed(batch);
                updateStatus("Сервер подключён", GRASS);
                if (composer.isEnabled()) {
                    send.setEnabled(true);
                }
            } catch (Exception invalidResponse) {
                error = invalidResponse;
            }
        }
        if (error != null) {
            updateStatus(errorText(error, false), 0xfff5b383);
            send.setEnabled(false);
        }
        schedule(error == null ? 1700 : 3300);
    }

    private void updateFeed(JSONObject batch) throws Exception {
        String nextEpoch = batch.getString("epoch");
        if (!nextEpoch.matches("[a-f0-9]{32}")) {
            throw new IllegalArgumentException();
        }
        if (!nextEpoch.equals(epoch)) {
            feed.removeAllViews();
            add(feed, empty, 28);
            empty.setVisibility(View.VISIBLE);
            epoch = nextEpoch;
            cursor = 0;
        }
        JSONArray messages = batch.getJSONArray("messages");
        boolean atBottom = !scroller.canScrollVertically(1);
        boolean appended = false;
        for (int index = 0; index < messages.length(); index++) {
            JSONObject message = messages.getJSONObject(index);
            long id = message.getLong("id");
            if (id <= cursor) {
                continue;
            }
            appendMessage(message.getString("name"), message.getString("text"));
            cursor = id;
            appended = true;
        }
        if (appended && atBottom) {
            ScrollView target = scroller;
            target.post(() -> target.fullScroll(View.FOCUS_DOWN));
        }
    }

    private void appendMessage(String author, String body) {
        empty.setVisibility(View.GONE);
        LinearLayout message = column();
        message.setPadding(dp(12), dp(8), dp(12), dp(9));
        message.setBackground(background(PANEL, LINE));
        TextView sender = text(author, 14, GRASS);
        sender.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        message.addView(sender);
        TextView content = text(body, 17, PAPER);
        content.setTextIsSelectable(true);
        add(message, content, 3);
        add(feed, message, 8);
        if (feed.getChildCount() > 201) {
            feed.removeViewAt(1);
        }
    }

    private static boolean validText(String value, int max) {
        if (value.isEmpty() || value.codePointCount(0, value.length()) > max) {
            return false;
        }
        return value.codePoints().noneMatch(character -> {
            int type = Character.getType(character);
            return character == '§' || type == Character.CONTROL || type == Character.FORMAT
                    || type == Character.SURROGATE || type == Character.LINE_SEPARATOR
                    || type == Character.PARAGRAPH_SEPARATOR;
        });
    }

    private void sendMessage() {
        if (!send.isEnabled() || api == null) {
            return;
        }
        String body = composer.getText().toString().trim();
        if (!validText(body, 240)) {
            composer.setError("Введите от 1 до 240 символов без управляющих знаков.");
            return;
        }
        ChatApi connection = api;
        String author = name;
        int request = generation;
        send.setEnabled(false);
        composer.setEnabled(false);
        network.execute(() -> {
            Exception failure = null;
            try {
                connection.send(author, body);
            } catch (Exception error) {
                failure = error;
            }
            Exception result = failure;
            ui.post(() -> {
                if (request != generation) {
                    return;
                }
                composer.setEnabled(true);
                send.setEnabled(true);
                if (result == null) {
                    composer.setText("");
                    schedule(0);
                } else {
                    composer.setError(errorText(result, true));
                }
            });
        });
    }

    private void updateStatus(String label, int color) {
        status.setText(label);
        status.setTextColor(color);
    }

    private String errorText(Exception error, boolean posting) {
        if (error instanceof ChatApi.HttpError) {
            switch (((ChatApi.HttpError) error).status) {
                case 401: return "Неверный ключ доступа";
                case 400: return "Проверьте текст сообщения";
                case 429: return "Шлюз занят. Попробуйте ещё раз";
                case 503: return posting ? "Командный блок не ответил" : "Minecraft недоступен";
                default: break;
            }
        }
        return posting ? "Шлюз не подтвердил доставку" : "Нет связи со шлюзом";
    }

    private final class SoilTexture extends View {
        private final Paint paint = new Paint();
        private final int[] soil = {0xff593d2b, 0xff745039, 0xff916447, 0xff684734, 0xff4d382b};
        private final int[] grass = {0xff476438, 0xff678846, 0xff779c50, 0xff587b3f};

        SoilTexture() {
            super(MainActivity.this);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            int size = Math.max(1, dp(7));
            Random random = new Random(27);
            for (int x = 0; x < getWidth(); x += size) {
                int grassDepth = random.nextInt(2) + 1;
                for (int y = 0; y < getHeight(); y += size) {
                    int[] palette = y / size < grassDepth ? grass : soil;
                    paint.setColor(palette[random.nextInt(palette.length)]);
                    canvas.drawRect(x, y, x + size, y + size, paint);
                }
            }
        }
    }
}

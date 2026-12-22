package com.vaultnet.storage;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {
    private static final int REQUEST_UPLOAD = 1;
    private static final int REQUEST_DOWNLOAD = 2;
    private static final String PREF_API_URL = "api_base_url";
    private static final int INK = Color.rgb(27, 35, 57);
    private static final int MUTED = Color.rgb(111, 121, 145);
    private static final int ACCENT = Color.rgb(82, 71, 220);
    private static final int SURFACE = Color.WHITE;
    private static final int BACKGROUND = Color.rgb(246, 247, 251);

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final List<VaultFile> files = new ArrayList<>();

    private LinearLayout body;
    private EditText emailInput;
    private EditText passwordInput;
    private String apiBaseUrl = "";
    private String accessToken;
    private String accountEmail;
    private String statusMessage = "Set the HTTPS address of your VaultNet server.";
    private boolean busy;
    private VaultFile pendingDownload;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        apiBaseUrl = getPreferences(MODE_PRIVATE).getString(PREF_API_URL, "");
        Window window = getWindow();
        window.setStatusBarColor(BACKGROUND);
        window.setNavigationBarColor(Color.WHITE);
        window.getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
        buildScreen();
    }

    @Override
    protected void onDestroy() {
        executor.shutdownNow();
        super.onDestroy();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null || data.getData() == null) return;
        if (requestCode == REQUEST_UPLOAD) {
            upload(data.getData());
        } else if (requestCode == REQUEST_DOWNLOAD && pendingDownload != null) {
            download(data.getData(), pendingDownload);
            pendingDownload = null;
        }
    }

    private void buildScreen() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BACKGROUND);

        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(22), dp(18), dp(22), dp(16));
        header.setBackgroundColor(SURFACE);

        TextView mark = text("V", 20, Color.WHITE, true);
        mark.setGravity(Gravity.CENTER);
        mark.setBackground(round(ACCENT, 16));
        header.addView(mark, new LinearLayout.LayoutParams(dp(42), dp(42)));

        LinearLayout brand = new LinearLayout(this);
        brand.setOrientation(LinearLayout.VERTICAL);
        brand.setPadding(dp(12), 0, 0, 0);
        brand.addView(text("VaultNet", 19, INK, true));
        TextView subtitle = text("SECURE CLOUD STORAGE", 10, MUTED, true);
        subtitle.setLetterSpacing(0.1f);
        brand.addView(subtitle);
        header.addView(brand, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1));

        TextView settings = text("SERVER", 10, MUTED, true);
        settings.setLetterSpacing(0.08f);
        settings.setContentDescription("Configure VaultNet server");
        settings.setOnClickListener(v -> promptForServer());
        header.addView(settings);
        root.addView(header);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(20), dp(22), dp(20), dp(28));
        scroll.addView(body);
        root.addView(scroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));
        setContentView(root);
        render();
    }

    private void render() {
        if (body == null) return;
        body.removeAllViews();
        body.addView(text("Your files, under your account.", 24, INK, true), bottom(6));
        body.addView(text("Sign in to upload and manage your VaultNet files.",
                14, MUTED, false), bottom(18));
        body.addView(serverCard(), bottom(18));

        if (busy) {
            LinearLayout progress = new LinearLayout(this);
            progress.setGravity(Gravity.CENTER_VERTICAL);
            ProgressBar indicator = new ProgressBar(this, null,
                    android.R.attr.progressBarStyleHorizontal);
            indicator.setIndeterminate(true);
            progress.addView(indicator, new LinearLayout.LayoutParams(dp(28), dp(3)));
            progress.addView(text(statusMessage, 12, MUTED, false), start(10));
            body.addView(progress, bottom(16));
        }

        if (accessToken == null) {
            renderSignIn();
        } else {
            renderVault();
        }
    }

    private View serverCard() {
        LinearLayout card = card();
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView icon = text("☁", 21, ACCENT, true);
        icon.setGravity(Gravity.CENTER);
        icon.setBackground(round(Color.rgb(241, 240, 255), 14));
        row.addView(icon, new LinearLayout.LayoutParams(dp(44), dp(44)));

        LinearLayout details = new LinearLayout(this);
        details.setOrientation(LinearLayout.VERTICAL);
        details.setPadding(dp(12), 0, 0, 0);
        details.addView(text(apiBaseUrl.isEmpty() ? "No server configured"
                : Uri.parse(apiBaseUrl).getHost(), 14, INK, true));
        details.addView(text(statusMessage, 11, MUTED, false), top(4));
        row.addView(details, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        card.addView(row);
        TextView configure = text(apiBaseUrl.isEmpty() ? "Set server address" : "Change server",
                12, ACCENT, true);
        configure.setOnClickListener(v -> promptForServer());
        card.addView(configure, top(12));
        return card;
    }

    private void renderSignIn() {
        LinearLayout authCard = card();
        authCard.addView(text("Connect your account", 18, INK, true));
        authCard.addView(text("Create an account or sign in. Your password is sent only "
                + "to the configured HTTPS server and is never saved by this app.",
                13, MUTED, false), top(6));

        emailInput = new EditText(this);
        emailInput.setSingleLine(true);
        emailInput.setHint("Email address");
        emailInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
        emailInput.setText(accountEmail == null ? "" : accountEmail);
        authCard.addView(emailInput, top(16));

        passwordInput = new EditText(this);
        passwordInput.setSingleLine(true);
        passwordInput.setHint("Password (12+ characters)");
        passwordInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        authCard.addView(passwordInput, top(8));

        Button signIn = actionButton("Sign in", true);
        signIn.setOnClickListener(v -> signIn());
        authCard.addView(signIn, top(16));
        Button register = actionButton("Create account", false);
        register.setOnClickListener(v -> register());
        authCard.addView(register, top(8));
        body.addView(authCard);
    }

    private void renderVault() {
        LinearLayout accountCard = card();
        LinearLayout accountRow = new LinearLayout(this);
        accountRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout identity = new LinearLayout(this);
        identity.setOrientation(LinearLayout.VERTICAL);
        identity.addView(text("Signed in", 11, MUTED, true));
        identity.addView(text(accountEmail, 14, INK, true), top(3));
        accountRow.addView(identity, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        TextView signOut = text("Sign out", 12, ACCENT, true);
        signOut.setOnClickListener(v -> signOut());
        accountRow.addView(signOut);
        accountCard.addView(accountRow);
        body.addView(accountCard, bottom(14));

        long totalBytes = 0;
        for (VaultFile file : files) totalBytes += file.sizeBytes;
        LinearLayout usageCard = card();
        usageCard.addView(text("YOUR VAULT", 10, MUTED, true));
        LinearLayout usage = new LinearLayout(this);
        usage.setPadding(0, dp(10), 0, dp(4));
        usage.addView(metricCell(Integer.toString(files.size()), "Files"));
        usage.addView(metricCell(formatSize(totalBytes), "Stored"));
        usageCard.addView(usage);
        TextView refresh = text(busy ? "Working…" : "Refresh file list", 12, ACCENT, true);
        refresh.setOnClickListener(v -> loadFiles());
        usageCard.addView(refresh, top(8));
        body.addView(usageCard, bottom(16));

        Button upload = actionButton("＋  Upload a file", true);
        upload.setOnClickListener(v -> chooseUpload());
        body.addView(upload, bottom(16));

        body.addView(text("Your files", 18, INK, true), bottom(10));
        if (files.isEmpty() && !busy) {
            LinearLayout empty = card();
            empty.addView(text("No files yet", 16, INK, true));
            empty.addView(text("Choose a file to upload it to your private account.",
                    13, MUTED, false), top(6));
            body.addView(empty);
        } else {
            for (VaultFile file : files) body.addView(fileRow(file), bottom(8));
        }
        body.addView(text("Uploads are stored on the configured server. They are not yet "
                + "sharded across hosting nodes.", 11, MUTED, false), top(16));
    }

    private View metricCell(String value, String caption) {
        LinearLayout cell = new LinearLayout(this);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.addView(text(value, 17, INK, true));
        cell.addView(text(caption, 11, MUTED, false), top(4));
        cell.setLayoutParams(new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        return cell;
    }

    private View fileRow(VaultFile file) {
        LinearLayout row = card();
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView icon = text("▤", 18, ACCENT, true);
        icon.setGravity(Gravity.CENTER);
        icon.setBackground(round(Color.rgb(241, 240, 255), 12));
        row.addView(icon, new LinearLayout.LayoutParams(dp(42), dp(42)));
        LinearLayout details = new LinearLayout(this);
        details.setOrientation(LinearLayout.VERTICAL);
        details.setPadding(dp(11), 0, dp(6), 0);
        details.addView(text(file.filename, 14, INK, true));
        details.addView(text(formatSize(file.sizeBytes), 11, MUTED, false), top(4));
        row.addView(details, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        row.addView(text("•••", 17, MUTED, true));
        row.setOnClickListener(v -> showFileActions(file));
        return row;
    }

    private void promptForServer() {
        if (busy) {
            toast("Wait for the current request to finish.");
            return;
        }
        EditText serverInput = new EditText(this);
        serverInput.setSingleLine(true);
        serverInput.setHint("https://storage.example.com");
        serverInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        serverInput.setText(apiBaseUrl);
        LinearLayout wrapper = new LinearLayout(this);
        wrapper.setPadding(dp(22), dp(6), dp(22), 0);
        wrapper.addView(serverInput);
        new AlertDialog.Builder(this)
                .setTitle("VaultNet server")
                .setMessage("Use the HTTPS base URL for your deployed VaultNet API.")
                .setView(wrapper)
                .setNegativeButton("Cancel", null)
                .setNeutralButton("Clear", (dialog, which) -> {
                    signOut();
                    apiBaseUrl = "";
                    getPreferences(MODE_PRIVATE).edit().remove(PREF_API_URL).apply();
                    statusMessage = "Set the HTTPS address of your VaultNet server.";
                    render();
                })
                .setPositiveButton("Save", (dialog, which) -> {
                    String value = serverInput.getText().toString().trim();
                    Uri parsed = Uri.parse(value);
                    if (!"https".equalsIgnoreCase(parsed.getScheme()) || parsed.getHost() == null
                            || parsed.getUserInfo() != null || parsed.getQuery() != null
                            || parsed.getFragment() != null) {
                        toast("Enter a valid HTTPS server address.");
                        return;
                    }
                    if (!value.equals(apiBaseUrl)) signOut();
                    apiBaseUrl = value.replaceAll("/+$", "");
                    getPreferences(MODE_PRIVATE).edit().putString(PREF_API_URL, apiBaseUrl).apply();
                    statusMessage = accessToken == null
                            ? "Server saved. Sign in to your account."
                            : "Server address saved.";
                    render();
                })
                .show();
    }

    private void register() {
        String email = emailInput == null ? "" : emailInput.getText().toString().trim();
        String password = passwordInput == null ? "" : passwordInput.getText().toString();
        if (apiBaseUrl.isEmpty()) {
            toast("Set your server address first.");
            return;
        }
        if (email.isEmpty() || password.length() < 12) {
            toast("Enter an email and a password of at least 12 characters.");
            return;
        }
        accountEmail = email;
        JSONObject body = new JSONObject();
        try {
            body.put("email", email);
            body.put("password", password);
        } catch (Exception e) {
            toast("Could not prepare account request.");
            return;
        }
        runTask("Creating account…", () -> requestJson("POST",
                "/api/v1/auth/register", body, null), result -> {
            statusMessage = "Account created. Sign in to continue.";
            render();
            toast(statusMessage);
        });
    }

    private void signIn() {
        String email = emailInput == null ? "" : emailInput.getText().toString().trim();
        String password = passwordInput == null ? "" : passwordInput.getText().toString();
        if (apiBaseUrl.isEmpty()) {
            toast("Set your server address first.");
            return;
        }
        if (email.isEmpty() || password.isEmpty()) {
            toast("Enter your email and password.");
            return;
        }
        accountEmail = email;
        JSONObject body = new JSONObject();
        try {
            body.put("email", email);
            body.put("password", password);
        } catch (Exception e) {
            toast("Could not prepare sign-in request.");
            return;
        }
        runTask("Signing in…", () -> requestJson("POST",
                "/api/v1/auth/login", body, null), result -> {
            accessToken = result.optString("access_token", null);
            if (accessToken == null || accessToken.isEmpty()) {
                accessToken = null;
                statusMessage = "Server returned no access token.";
                toast(statusMessage);
                return;
            }
            if (passwordInput != null) passwordInput.setText("");
            statusMessage = "Signed in.";
            loadFiles();
        });
    }

    private void signOut() {
        accessToken = null;
        files.clear();
        pendingDownload = null;
        statusMessage = "Sign in to your VaultNet account.";
        render();
    }

    private void loadFiles() {
        if (accessToken == null || busy) return;
        String token = accessToken;
        runTask("Loading your files…", () -> {
            JSONObject result = requestJson("GET", "/api/v1/storage/files", null, token);
            JSONArray entries = result.getJSONArray("files");
            List<VaultFile> loaded = new ArrayList<>();
            for (int i = 0; i < entries.length(); i++) {
                JSONObject entry = entries.getJSONObject(i);
                loaded.add(new VaultFile(
                        entry.getString("id"),
                        entry.getString("filename"),
                        entry.getString("content_type"),
                        entry.getLong("size_bytes")));
            }
            return loaded;
        }, loaded -> {
            files.clear();
            files.addAll(loaded);
            statusMessage = "Signed in.";
        });
    }

    private void chooseUpload() {
        if (busy) {
            toast("Wait for the current request to finish.");
            return;
        }
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivityForResult(intent, REQUEST_UPLOAD);
    }

    private void upload(Uri source) {
        if (accessToken == null || busy) return;
        String token = accessToken;
        runTask("Uploading file…", () -> parseFile(uploadRequest(source, token)), uploaded -> {
            files.add(0, uploaded);
            statusMessage = "Upload complete.";
            toast("Upload complete");
        });
    }

    private JSONObject uploadRequest(Uri source, String token) throws Exception {
        String filename = getDisplayName(source);
        String fallbackName = filename.replaceAll("[^A-Za-z0-9._ -]", "_")
                .replace("\"", "_").replace("\\", "_");
        if (fallbackName.isEmpty()) fallbackName = "upload";
        String mime = getContentResolver().getType(source);
        if (mime == null || !mime.matches("[A-Za-z0-9.+-]+/[A-Za-z0-9.+-]+")) {
            mime = "application/octet-stream";
        }
        String boundary = "VaultNet-" + UUID.randomUUID();
        HttpURLConnection connection = openConnection("/api/v1/storage/files", token);
        connection.setRequestMethod("POST");
        connection.setDoOutput(true);
        connection.setChunkedStreamingMode(64 * 1024);
        connection.setRequestProperty("Content-Type", "multipart/form-data; boundary=" + boundary);
        try {
            try (InputStream input = getContentResolver().openInputStream(source);
                 OutputStream output = connection.getOutputStream()) {
                if (input == null) throw new IllegalStateException("Could not read the selected file.");
                output.write(("--" + boundary + "\r\n"
                        + "Content-Disposition: form-data; name=\"file\"; filename=\""
                        + fallbackName + "\"\r\n"
                        + "Content-Type: " + mime + "\r\n\r\n").getBytes(StandardCharsets.UTF_8));
                copy(input, output);
                output.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
            }
            return readJsonResponse(connection);
        } finally {
            connection.disconnect();
        }
    }

    private void showFileActions(VaultFile file) {
        new AlertDialog.Builder(this)
                .setTitle(file.filename)
                .setItems(new String[]{"Download to device", "Delete from VaultNet"}, (dialog, which) -> {
                    if (which == 0) chooseDownload(file);
                    else confirmDelete(file);
                })
                .show();
    }

    private void chooseDownload(VaultFile file) {
        if (busy) {
            toast("Wait for the current request to finish.");
            return;
        }
        pendingDownload = file;
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType(file.contentType);
        intent.putExtra(Intent.EXTRA_TITLE, file.filename);
        intent.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        startActivityForResult(intent, REQUEST_DOWNLOAD);
    }

    private void download(Uri destination, VaultFile file) {
        if (accessToken == null || busy) return;
        String token = accessToken;
        runTask("Downloading file…", () -> {
            HttpURLConnection connection = openConnection(
                    "/api/v1/storage/files/" + Uri.encode(file.id) + "/download", token);
            connection.setRequestMethod("GET");
            try {
                int code = connection.getResponseCode();
                if (code < 200 || code >= 300) throw apiError(connection, code);
                try (InputStream input = connection.getInputStream();
                     OutputStream output = getContentResolver().openOutputStream(destination, "w")) {
                    if (output == null) {
                        throw new IllegalStateException("Could not write the selected destination.");
                    }
                    copy(input, output);
                }
                return Boolean.TRUE;
            } finally {
                connection.disconnect();
            }
        }, ignored -> {
            statusMessage = "Download complete.";
            toast("Download complete");
        });
    }

    private void confirmDelete(VaultFile file) {
        new AlertDialog.Builder(this)
                .setTitle("Delete file?")
                .setMessage(file.filename + " will be removed from your VaultNet account.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Delete", (dialog, which) -> deleteFile(file))
                .show();
    }

    private void deleteFile(VaultFile file) {
        if (accessToken == null || busy) return;
        String token = accessToken;
        runTask("Deleting file…", () -> {
            HttpURLConnection connection = openConnection(
                    "/api/v1/storage/files/" + Uri.encode(file.id), token);
            connection.setRequestMethod("DELETE");
            try {
                int code = connection.getResponseCode();
                if (code < 200 || code >= 300) throw apiError(connection, code);
                return Boolean.TRUE;
            } finally {
                connection.disconnect();
            }
        }, ignored -> {
            files.remove(file);
            statusMessage = "File deleted.";
            render();
            toast("File deleted");
        });
    }

    private JSONObject requestJson(String method, String path, JSONObject body, String token)
            throws Exception {
        HttpURLConnection connection = openConnection(path, token);
        try {
            connection.setRequestMethod(method);
            if (body != null) {
                connection.setDoOutput(true);
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                try (OutputStream output = connection.getOutputStream()) {
                    output.write(body.toString().getBytes(StandardCharsets.UTF_8));
                }
            }
            return readJsonResponse(connection);
        } finally {
            connection.disconnect();
        }
    }

    private HttpURLConnection openConnection(String path, String token) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL(apiBaseUrl + path).openConnection();
        connection.setConnectTimeout(15000);
        connection.setReadTimeout(30000);
        connection.setInstanceFollowRedirects(false);
        connection.setRequestProperty("Accept", "application/json");
        if (token != null) connection.setRequestProperty("Authorization", "Bearer " + token);
        return connection;
    }

    private JSONObject readJsonResponse(HttpURLConnection connection) throws Exception {
        int code = connection.getResponseCode();
        if (code < 200 || code >= 300) throw apiError(connection, code);
        String body = readText(connection.getInputStream(), 1024 * 1024);
        return new JSONObject(body);
    }

    private ApiException apiError(HttpURLConnection connection, int code) {
        String detail = "HTTP " + code;
        try {
            InputStream error = connection.getErrorStream();
            if (error != null) {
                JSONObject body = new JSONObject(readText(error, 64 * 1024));
                detail = body.optString("detail", detail);
            }
        } catch (Exception ignored) {
            // Keep the HTTP status when the server does not return a JSON error.
        }
        return new ApiException(code, detail);
    }

    private String readText(InputStream input, int maxBytes) throws Exception {
        if (input == null) return "";
        try (InputStream stream = input; ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = stream.read(buffer)) != -1) {
                if (output.size() + read > maxBytes) {
                    throw new IllegalStateException("Server response is too large.");
                }
                output.write(buffer, 0, read);
            }
            return output.toString(StandardCharsets.UTF_8.name());
        }
    }

    private String getDisplayName(Uri uri) {
        try (Cursor cursor = getContentResolver().query(uri,
                new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int column = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (column >= 0) {
                    String name = cursor.getString(column);
                    if (name != null && !name.trim().isEmpty()) return name;
                }
            }
        } catch (Exception ignored) {
            // Fall back to the final URI segment.
        }
        String name = uri.getLastPathSegment();
        return name == null ? "upload" : name;
    }

    private void copy(InputStream input, OutputStream output) throws Exception {
        byte[] buffer = new byte[64 * 1024];
        int read;
        while ((read = input.read(buffer)) != -1) output.write(buffer, 0, read);
        output.flush();
    }

    private VaultFile parseFile(JSONObject value) throws Exception {
        return new VaultFile(
                value.getString("id"),
                value.getString("filename"),
                value.getString("content_type"),
                value.getLong("size_bytes"));
    }

    private <T> void runTask(String message, GenericTask<T> task, ApiSuccess<T> success) {
        runTaskInternal(message, task, success);
    }

    private <T> void runTaskInternal(String message, GenericTask<T> task, ApiSuccess<T> success) {
        if (busy) {
            toast("Wait for the current request to finish.");
            return;
        }
        busy = true;
        statusMessage = message;
        render();
        executor.execute(() -> {
            try {
                T result = task.run();
                mainHandler.post(() -> {
                    busy = false;
                    success.accept(result);
                    render();
                });
            } catch (Exception e) {
                mainHandler.post(() -> {
                    busy = false;
                    if (e instanceof ApiException && ((ApiException) e).statusCode == 401) {
                        accessToken = null;
                        files.clear();
                        statusMessage = "Session expired. Sign in again.";
                    } else {
                        statusMessage = "Request failed: " + messageOf(e);
                    }
                    render();
                    toast(statusMessage);
                });
            }
        });
    }

    private String messageOf(Exception exception) {
        String message = exception.getMessage();
        return message == null || message.trim().isEmpty()
                ? exception.getClass().getSimpleName() : message;
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
    }

    private LinearLayout card() {
        LinearLayout view = new LinearLayout(this);
        view.setOrientation(LinearLayout.VERTICAL);
        view.setPadding(dp(16), dp(16), dp(16), dp(16));
        view.setBackground(round(SURFACE, 18));
        return view;
    }

    private TextView text(String value, int size, int color, boolean bold) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        if (bold) view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return view;
    }

    private Button actionButton(String label, boolean primary) {
        Button button = new Button(this);
        button.setText(label);
        button.setTextSize(14);
        button.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        button.setAllCaps(false);
        button.setTextColor(primary ? Color.WHITE : ACCENT);
        button.setBackground(round(primary ? ACCENT : Color.rgb(241, 240, 255), 14));
        button.setMinHeight(0);
        button.setMinimumHeight(0);
        button.setPadding(dp(12), 0, dp(12), 0);
        return button;
    }

    private GradientDrawable round(int color, int radius) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(dp(radius));
        return drawable;
    }

    private LinearLayout.LayoutParams bottom(int margin) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        params.bottomMargin = dp(margin);
        return params;
    }

    private LinearLayout.LayoutParams top(int margin) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        params.topMargin = dp(margin);
        return params;
    }

    private LinearLayout.LayoutParams start(int margin) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        params.leftMargin = dp(margin);
        return params;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private String formatSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format(Locale.getDefault(), "%.1f KB", bytes / 1024.0);
        if (bytes < 1024L * 1024 * 1024) {
            return String.format(Locale.getDefault(), "%.1f MB", bytes / (1024.0 * 1024));
        }
        return String.format(Locale.getDefault(), "%.1f GB", bytes / (1024.0 * 1024 * 1024));
    }

    private interface GenericTask<T> {
        T run() throws Exception;
    }

    private interface ApiSuccess<T> {
        void accept(T value);
    }

    private static final class VaultFile {
        final String id;
        final String filename;
        final String contentType;
        final long sizeBytes;

        VaultFile(String id, String filename, String contentType, long sizeBytes) {
            this.id = id;
            this.filename = filename;
            this.contentType = contentType;
            this.sizeBytes = sizeBytes;
        }
    }

    private static final class ApiException extends Exception {
        final int statusCode;

        ApiException(int statusCode, String message) {
            super(message);
            this.statusCode = statusCode;
        }
    }
}

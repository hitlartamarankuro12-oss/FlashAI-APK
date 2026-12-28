package com.flashai.app;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.speech.RecognitionListener;
import android.speech.tts.TextToSpeech;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {

    private static final int MIC_PERMISSION = 101;
    private static final int FILE_CHOOSER = 202;

    private WebView webView;
    private TextToSpeech tts;
    private SpeechRecognizer recognizer;
    private ValueCallback<Uri[]> fileCallback;
    private boolean voicePending = false;

    private final ExecutorService io =
        Executors.newSingleThreadExecutor();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        tts = new TextToSpeech(this, status -> {
            if (status == TextToSpeech.SUCCESS) {
                tts.setLanguage(Locale.getDefault());
            }
        });

        webView = new WebView(this);

        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setAllowFileAccess(true);
        settings.setMediaPlaybackRequiresUserGesture(false);

        webView.setWebViewClient(new WebViewClient());

        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(
                WebView view,
                ValueCallback<Uri[]> callback,
                FileChooserParams params
            ) {
                if (fileCallback != null) {
                    fileCallback.onReceiveValue(null);
                }

                fileCallback = callback;

                try {
                    startActivityForResult(
                        params.createIntent(),
                        FILE_CHOOSER
                    );
                    return true;
                } catch (Exception e) {
                    fileCallback = null;
                    return false;
                }
            }
        });

        webView.addJavascriptInterface(
            new FlashBridge(),
            "FlashNative"
        );

        setContentView(webView);
        webView.loadUrl("file:///android_asset/index.html");
    }

    private void emit(String javascript) {
        runOnUiThread(() -> {
            if (webView != null) {
                webView.evaluateJavascript(javascript, null);
            }
        });
    }

    private void error(String message) {
        emit("window.onNativeError(" +
            JSONObject.quote(message) + ")");
    }

    @Override
    public void onRequestPermissionsResult(
        int requestCode,
        String[] permissions,
        int[] results
    ) {
        super.onRequestPermissionsResult(
            requestCode, permissions, results
        );

        if (requestCode == MIC_PERMISSION && voicePending) {
            voicePending = false;

            if (results.length > 0 &&
                results[0] == PackageManager.PERMISSION_GRANTED) {
                startRecognition();
            } else {
                error("Microphone permission was not granted.");
            }
        }
    }

    private void startRecognition() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            error("Speech recognition is unavailable.");
            return;
        }

        if (recognizer != null) {
            recognizer.destroy();
        }

        recognizer = SpeechRecognizer.createSpeechRecognizer(this);

        recognizer.setRecognitionListener(new RecognitionListener() {
            @Override
            public void onResults(Bundle results) {
                ArrayList<String> values =
                    results.getStringArrayList(
                        SpeechRecognizer.RESULTS_RECOGNITION
                    );

                String result =
                    values != null && !values.isEmpty()
                    ? values.get(0) : "";

                emit("window.onVoiceResult(" +
                    JSONObject.quote(result) + ")");

                recognizer.destroy();
                recognizer = null;
            }

            @Override
            public void onError(int code) {
                error("Voice recognition error: " + code);

                if (recognizer != null) {
                    recognizer.destroy();
                    recognizer = null;
                }
            }

            @Override public void onReadyForSpeech(Bundle b) {}
            @Override public void onBeginningOfSpeech() {}
            @Override public void onRmsChanged(float v) {}
            @Override public void onBufferReceived(byte[] b) {}
            @Override public void onEndOfSpeech() {}
            @Override public void onPartialResults(Bundle b) {}
            @Override public void onEvent(int i, Bundle b) {}
        });

        Intent intent = new Intent(
            RecognizerIntent.ACTION_RECOGNIZE_SPEECH
        );

        intent.putExtra(
            RecognizerIntent.EXTRA_LANGUAGE_MODEL,
            RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
        );

        intent.putExtra(
            RecognizerIntent.EXTRA_LANGUAGE,
            Locale.getDefault()
        );

        recognizer.startListening(intent);
    }

    public class FlashBridge {

        @JavascriptInterface
        public void speak(String text) {
            runOnUiThread(() -> {
                if (tts != null) {
                    tts.speak(
                        text,
                        TextToSpeech.QUEUE_FLUSH,
                        null,
                        "flash_response"
                    );
                }
            });
        }

        @JavascriptInterface
        public void startVoiceInput() {
            runOnUiThread(() -> {
                if (checkSelfPermission(
                    Manifest.permission.RECORD_AUDIO
                ) != PackageManager.PERMISSION_GRANTED) {

                    voicePending = true;

                    requestPermissions(
                        new String[]{
                            Manifest.permission.RECORD_AUDIO
                        },
                        MIC_PERMISSION
                    );
                } else {
                    startRecognition();
                }
            });
        }

        @JavascriptInterface
        public void searchDuckDuckGo(String query) {
            if (query == null || query.trim().isEmpty()) {
                error("Enter something to search.");
                return;
            }

            io.execute(() -> {
                HttpURLConnection connection = null;

                try {
                    String encoded = URLEncoder.encode(
                        query.trim(), "UTF-8"
                    );

                    URL url = new URL(
                        "https://api.duckduckgo.com/?q=" +
                        encoded +
                        "&format=json&no_html=1"
                    );

                    connection = (HttpURLConnection)
                        url.openConnection();

                    connection.setConnectTimeout(15000);
                    connection.setReadTimeout(15000);

                    StringBuilder response = new StringBuilder();

                    try (BufferedReader reader =
                        new BufferedReader(
                            new InputStreamReader(
                                connection.getInputStream(),
                                "UTF-8"
                            )
                        )) {

                        String line;

                        while ((line = reader.readLine()) != null) {
                            response.append(line);
                        }
                    }

                    emit("window.onSearchResult(" +
                        JSONObject.quote(response.toString()) + ")");

                } catch (Exception e) {
                    error("Search failed: " + e.getMessage());

                } finally {
                    if (connection != null) {
                        connection.disconnect();
                    }
                }
            });
        }
    }

    @Override
    protected void onActivityResult(
        int requestCode,
        int resultCode,
        Intent data
    ) {
        super.onActivityResult(requestCode, resultCode, data);

        if (requestCode == FILE_CHOOSER && fileCallback != null) {
            Uri[] result =
                WebChromeClient.FileChooserParams.parseResult(
                    resultCode, data
                );

            fileCallback.onReceiveValue(result);
            fileCallback = null;
        }
    }

    @Override
    protected void onDestroy() {
        if (recognizer != null) {
            recognizer.destroy();
        }

        if (tts != null) {
            tts.stop();
            tts.shutdown();
        }

        io.shutdownNow();

        if (webView != null) {
            webView.destroy();
            webView = null;
        }

        super.onDestroy();
    }
}

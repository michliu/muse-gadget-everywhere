package ai.muse.gadgeteverywhere.doll;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Color;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.view.MotionEvent;
import android.webkit.ConsoleMessage;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import java.io.InputStream;

/**
 * 3D Saint Bernard puppy (fork.8, ported from FloatLayer 2.21.1): a
 * transparent WebView running three.js over the bundled dog3d.glb, all
 * offline in assets. Touch is not intercepted; DollOverlay's drag/tap
 * handling owns it. The page reports ready/error through the Android
 * bridge; DollOverlay falls back to the 2D puppy on error or timeout.
 */
public class Dog3DView extends WebView {

    interface ErrorListener { void onError(String message); }

    private ErrorListener errorListener;
    private boolean ready = false;
    private final java.util.Queue<String> pending = new java.util.ArrayDeque<>();
    private final Handler main = new Handler(Looper.getMainLooper());
    private long speakUntil = 0;
    private final Runnable speakPulse = new Runnable() {
        @Override public void run() {
            if (System.currentTimeMillis() >= speakUntil) return;
            double amp = 0.45 + 0.4 * Math.abs(Math.sin(System.currentTimeMillis() / 130.0));
            call("window.doll&&doll.setSpeaking(" + amp + ")");
            main.postDelayed(this, 240);
        }
    };

    void setErrorListener(ErrorListener l) { this.errorListener = l; }

    @SuppressLint("SetJavaScriptEnabled")
    public Dog3DView(Context context) {
        super(context);
        setBackgroundColor(Color.TRANSPARENT);
        setClickable(false);
        setFocusable(false);
        setFocusableInTouchMode(false);
        setVerticalScrollBarEnabled(false);
        setHorizontalScrollBarEnabled(false);
        WebSettings ws = getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setAllowFileAccess(true);
        ws.setAllowContentAccess(false);
        setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onConsoleMessage(ConsoleMessage msg) {
                if (msg.messageLevel() == ConsoleMessage.MessageLevel.ERROR
                        && errorListener != null) {
                    errorListener.onError(msg.message());
                }
                return true;
            }
        });
        // ES modules and fetch are CORS-blocked under file://, so assets are
        // served through an intercepted https origin, as in FloatLayer.
        setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view,
                                                              WebResourceRequest request) {
                Uri uri = request.getUrl();
                if (!"appassets.androidplatform.net".equals(uri.getHost())) return null;
                String path = uri.getPath();
                if (path == null) path = "";
                else if (path.startsWith("/")) path = path.substring(1);
                try {
                    InputStream in = getContext().getAssets().open(path);
                    String mime = path.endsWith(".html") ? "text/html"
                            : path.endsWith(".js") ? "text/javascript"
                            : "application/octet-stream";
                    return new WebResourceResponse(mime,
                            path.endsWith(".glb") ? null : "utf-8", in);
                } catch (Exception e) {
                    return new WebResourceResponse("text/plain", "utf-8", null);
                }
            }
        });
        addJavascriptInterface(new Bridge(), "Android");
        loadUrl("https://appassets.androidplatform.net/doll/dog3d.html");
    }

    private final class Bridge {
        @JavascriptInterface
        public void ready() {
            post(() -> {
                ready = true;
                String js;
                while ((js = pending.poll()) != null) evaluateJavascript(js, null);
            });
        }

        @JavascriptInterface
        public void error(String message) {
            post(() -> {
                if (errorListener != null) errorListener.onError(message);
            });
        }
    }

    private void call(String js) {
        if (ready) evaluateJavascript(js, null);
        else pending.add(js);
    }

    boolean isReady() { return ready; }

    /** Card arrived: sit up and raise a paw (the page's wave pose). */
    public void wave() { call("window.doll&&doll.wave()"); }

    /** Tap-to-pet. */
    public void pet() { call("window.doll&&doll.pet()"); }

    /** Alarm ringing: startle awake. */
    public void wakeUp() { call("window.doll&&doll.wake()"); }

    /** Waiting on Muse: head tilt, then the page settles into a sit. */
    public void thinking() { call("window.doll&&doll.setMood('thinking',60000)"); }

    /** Speaking along with speech.say / the answer bubble. */
    public void say(String text) {
        long dur = Math.max(2500, Math.min(12000, text.length() * 180L));
        speakUntil = System.currentTimeMillis() + dur;
        call("window.doll&&doll.setMood('happy'," + dur + ")");
        main.removeCallbacks(speakPulse);
        main.post(speakPulse);
    }

    /** Screen off: stop the render loop; on: resume. */
    public void setPaused(boolean paused) {
        call("window.doll&&doll.setPaused(" + paused + ")");
    }

    public void destroyView() {
        try {
            main.removeCallbacks(speakPulse);
            loadUrl("about:blank");
            removeJavascriptInterface("Android");
            destroy();
        } catch (Exception ignored) {
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        return false; // DollOverlay owns drag and tap.
    }
}

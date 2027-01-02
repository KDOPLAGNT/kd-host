package com.kd.host;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.*;
import android.view.Gravity;
import android.webkit.*;
import android.widget.TextView;

/** Shows the panel that HostService runs on this phone. */
public class MainActivity extends Activity {
    private final Handler handler = new Handler(Looper.getMainLooper());
    private WebView web;
    private ValueCallback<Uri[]> picking;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        startForegroundService(new Intent(this, HostService.class));
        TextView wait = new TextView(this);
        wait.setTextColor(0xFFF6EEEE);
        wait.setTextSize(17);
        wait.setGravity(Gravity.CENTER);
        setContentView(wait);
        handler.post(new Runnable() {
            public void run() {
                if (HostService.ready) { open(); return; }
                wait.setText(HostService.status);
                handler.postDelayed(this, 500);
            }
        });
    }

    private void open() {
        String home = "http://127.0.0.1:" + HostService.PORT + "/";
        web = new WebView(this);
        web.setBackgroundColor(0xFF08070A);
        web.setFitsSystemWindows(true);
        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setDomStorageEnabled(true);
        CookieManager.getInstance().setCookie(home, "kd=" + HostService.TOKEN + "; Path=/");
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                if ("127.0.0.1".equals(r.getUrl().getHost())) return false;
                startActivity(new Intent(Intent.ACTION_VIEW, r.getUrl()));
                return true;
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> callback, FileChooserParams params) {
                if (picking != null) picking.onReceiveValue(null);
                picking = callback;
                startActivityForResult(params.createIntent(), 1);
                return true;
            }
        });
        setContentView(web);
        web.loadUrl(home);
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        if (picking != null) picking.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(result, data));
        picking = null;
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}

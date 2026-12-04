package es.davidsmh.adminpanel;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import androidx.webkit.WebSettingsCompat;
import androidx.webkit.WebViewFeature;

/**
 * Envoltorio nativo del panel. Muestra una pantalla de acceso propia y, al pulsar,
 * lanza el flujo OIDC (oauth2-proxy -> Pocket ID) dentro del WebView. La sesion vive
 * en la cookie de oauth2-proxy; sin cookie no se carga el panel.
 */
public class MainActivity extends Activity {
    private static final String PANEL_HOST = "admin.davidsmh.es";
    private static final String ID_HOST = "id.davidsmh.es";
    private static final String PANEL_URL = "https://" + PANEL_HOST + "/";
    private static final String LOGIN_SCHEME = "adminpanel";   // vuelta del login en Chrome: adminpanel://auth?code=…
    private static final String COOKIE_NAME = "_oauth2_proxy_admin";

    private WebView web;
    private String pendingUrl;   // enlace recibido (App Link) que se abre en cuanto haya sesion
    private LinearLayout loginView;
    private Button loginBtn;
    private TextView status;
    private ProgressBar spinner;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.parseColor("#0F1115"));

        web = new WebView(this);
        web.setBackgroundColor(Color.parseColor("#0F1115"));
        web.setVisibility(View.INVISIBLE);
        root.addView(web, new FrameLayout.LayoutParams(-1, -1));

        loginView = buildLogin();
        root.addView(loginView, new FrameLayout.LayoutParams(-1, -1));
        setContentView(root);

        setupWebView();
        if (b == null) Updater.check(this);

        String link = deepLink(getIntent());
        if (AppLogin.isCallback(getIntent().getData(), LOGIN_SCHEME)) { completeLogin(getIntent().getData()); return; }
        if (b != null && link == null) web.restoreState(b);
        else if (hasSession()) {
            showLoading("Entrando…");
            web.loadUrl(link != null ? link : PANEL_URL);
        } else { pendingUrl = link; showLogin(null); }
    }

    /** URL del panel recibida por un App Link (p. ej. un boton de un email de avisos), o null. */
    private String deepLink(Intent i) {
        Uri d = i == null ? null : i.getData();
        if (d == null || !"https".equals(d.getScheme()) || !PANEL_HOST.equals(d.getHost())) return null;
        String p = d.getPath() == null ? "" : d.getPath();
        return p.startsWith("/oauth2") || p.startsWith("/.well-known") || p.startsWith("/app/") ? PANEL_URL : d.toString();
    }

    @Override
    protected void onNewIntent(Intent i) {   // la app ya estaba abierta (singleTask) y llega otro enlace
        super.onNewIntent(i);
        setIntent(i);
        if (AppLogin.isCallback(i.getData(), LOGIN_SCHEME)) { completeLogin(i.getData()); return; }
        String link = deepLink(i);
        if (link == null) return;
        if (hasSession()) { web.loadUrl(link); revealWeb(); }
        else { pendingUrl = link; showLogin(null); }
    }

    private LinearLayout buildLogin() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setGravity(Gravity.CENTER);
        l.setPadding(dp(32), dp(32), dp(32), dp(32));
        l.setBackgroundColor(Color.parseColor("#0F1115"));
        l.setClickable(true);

        TextView title = new TextView(this);
        title.setText("Admin Panel");
        title.setTextColor(Color.WHITE);
        title.setTextSize(28);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setGravity(Gravity.CENTER);
        l.addView(title);

        TextView sub = new TextView(this);
        sub.setText("Inicia sesión con tu cuenta de Pocket ID para continuar");
        sub.setTextColor(Color.parseColor("#9AA3B2"));
        sub.setTextSize(15);
        sub.setGravity(Gravity.CENTER);
        sub.setPadding(0, dp(8), 0, dp(32));
        l.addView(sub);

        loginBtn = new Button(this);
        loginBtn.setText("Entrar con Pocket ID");
        loginBtn.setAllCaps(false);
        loginBtn.setTextColor(Color.WHITE);
        loginBtn.setTextSize(16);
        GradientDrawable g = new GradientDrawable();
        g.setColor(Color.parseColor("#4C8DFF"));
        g.setCornerRadius(dp(12));
        loginBtn.setBackground(g);
        loginBtn.setPadding(dp(24), dp(14), dp(24), dp(14));
        // Pocket ID se abre en Chrome: dentro del WebView las passkeys no funcionan (ver AppLogin)
        loginBtn.setOnClickListener(v -> {
            AppLogin.start(this, "https://" + PANEL_HOST);
            status.setText("Completa el inicio de sesión en Chrome; volverás aquí solo.");
        });
        l.addView(loginBtn, new LinearLayout.LayoutParams(-1, dp(52)));

        spinner = new ProgressBar(this);
        spinner.setVisibility(View.GONE);
        l.addView(spinner, new LinearLayout.LayoutParams(dp(40), dp(40)));

        status = new TextView(this);
        status.setTextColor(Color.parseColor("#9AA3B2"));
        status.setTextSize(14);
        status.setGravity(Gravity.CENTER);
        status.setPadding(0, dp(16), 0, 0);
        l.addView(status);
        return l;
    }

    private void setupWebView() {
        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(true);
        cm.setAcceptThirdPartyCookies(web, false);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        s.setSupportMultipleWindows(false);
        // Passkeys (WebAuthn) en el WebView via Credential Manager; requiere assetlinks.json en id.davidsmh.es
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_AUTHENTICATION))
            WebSettingsCompat.setWebAuthenticationSupport(s, WebSettingsCompat.WEB_AUTHENTICATION_SUPPORT_FOR_APP);

        web.setWebChromeClient(new WebChromeClient());
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                Uri u = r.getUrl();
                String path = u.getPath() == null ? "" : u.getPath();
                // sesion caducada (oauth2-proxy manda al login): se entra otra vez por Chrome, no en el WebView
                if (ID_HOST.equals(u.getHost()) || (PANEL_HOST.equals(u.getHost()) && path.startsWith("/oauth2/sign_in"))) {
                    showLogin("Tu sesión ha caducado. Vuelve a entrar.");
                    return true;
                }
                if ("https".equals(u.getScheme()) && PANEL_HOST.equals(u.getHost())) return false;
                try { startActivity(new Intent(Intent.ACTION_VIEW, u)); } catch (Exception ignored) {}
                return true;
            }

            @Override
            public void onPageStarted(WebView v, String url, Bitmap f) {
            }

            @Override
            public void onPageFinished(WebView v, String url) {
                CookieManager.getInstance().flush();
                Uri u = Uri.parse(url);
                String p = u.getPath() == null ? "" : u.getPath();
                if (PANEL_HOST.equals(u.getHost()) && !p.startsWith("/oauth2") && hasSession()) {
                    if (pendingUrl != null) { String go = pendingUrl; pendingUrl = null; v.loadUrl(go); }   // tras el login, abrir el enlace pendiente
                    revealWeb();
                }
            }

            @Override
            public void onReceivedError(WebView v, WebResourceRequest r, WebResourceError e) {
                if (r.isForMainFrame()) {
                    showLogin("No se pudo conectar. Comprueba tu conexión e inténtalo de nuevo.");
                }
            }
        });
    }

    /** Vuelta del login en Chrome: canjear el codigo por la sesion y entrar (o abrir el enlace pendiente). */
    private void completeLogin(Uri data) {
        showLoading("Entrando…");
        AppLogin.finish(this, data, "https://" + PANEL_HOST, (ok, msg) -> {
            if (ok) { String go = pendingUrl != null ? pendingUrl : PANEL_URL; pendingUrl = null; web.loadUrl(go); }
            else showLogin(msg);
        });
    }

    private boolean hasSession() {
        String c = CookieManager.getInstance().getCookie(PANEL_URL);
        return c != null && c.contains(COOKIE_NAME);
    }

    private void revealWeb() {
        web.setVisibility(View.VISIBLE);
        loginView.setVisibility(View.GONE);
    }

    private void showLoading(String msg) {
        loginView.setVisibility(View.VISIBLE);
        loginBtn.setVisibility(View.GONE);
        spinner.setVisibility(View.VISIBLE);
        status.setText(msg);
    }

    private void showLogin(String msg) {
        web.setVisibility(View.INVISIBLE);
        loginView.setVisibility(View.VISIBLE);
        loginBtn.setVisibility(View.VISIBLE);
        spinner.setVisibility(View.GONE);
        status.setText(msg == null ? "" : msg);
    }

    @Override
    public void onBackPressed() {
        if (web.getVisibility() == View.VISIBLE && web.canGoBack()) web.goBack();
        else super.onBackPressed();
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        web.saveState(out);
    }

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }
}

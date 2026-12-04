package es.davidsmh.adminpanel;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.util.Base64;
import android.webkit.CookieManager;

import androidx.browser.customtabs.CustomTabsIntent;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Scanner;

/**
 * Inicio de sesion con Pocket ID en una pestaña de Chrome (Custom Tab) en vez de en el WebView.
 *
 * Por que: dentro de un WebView, WebAuthn firma con el origen «android:apk-key-hash:…» y Pocket ID
 * solo acepta https://id.davidsmh.es, asi que las passkeys fallan. En Chrome funcionan siempre.
 *
 * Flujo (tipo AppAuth/PKCE): verifier aleatorio → Chrome abre BASE/app/handoff?c=sha256(verifier)
 * (pasa por Pocket ID) → el servidor vuelve a la app con SCHEME://auth?code=… (intent:// con el paquete
 * fijado) → POST BASE/app/redeem {code, verifier} → cookie de oauth2-proxy → CookieManager del WebView.
 */
final class AppLogin {
    private static final String PREFS = "app_login";

    interface Done { void run(boolean ok, String msg); }

    /** Abre el login en Chrome. El verifier se guarda: Android puede cerrar la app mientras tanto. */
    static void start(Activity a, String base) {
        byte[] r = new byte[32];
        new SecureRandom().nextBytes(r);
        String verifier = b64(r);
        a.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("verifier", verifier).apply();
        Uri url = Uri.parse(base + "/app/handoff?c=" + b64(sha256(verifier)));
        try {
            new CustomTabsIntent.Builder().setShowTitle(true).build().launchUrl(a, url);
        } catch (Exception e) {   // sin navegador compatible con Custom Tabs: el navegador normal
            a.startActivity(new android.content.Intent(android.content.Intent.ACTION_VIEW, url));
        }
    }

    /** ¿Es la vuelta del login (SCHEME://auth?code=…)? */
    static boolean isCallback(Uri d, String scheme) {
        return d != null && scheme.equals(d.getScheme()) && "auth".equals(d.getHost()) && d.getQueryParameter("code") != null;
    }

    /** Canjea el codigo por la sesion (en segundo plano) y la guarda en el WebView. */
    static void finish(Activity a, Uri d, String base, Done done) {
        SharedPreferences sp = a.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        final String verifier = sp.getString("verifier", null);
        sp.edit().remove("verifier").apply();
        final String code = d.getQueryParameter("code");
        new Thread(() -> {
            boolean ok = false;
            String msg = "No se pudo iniciar sesión";
            try {
                if (verifier == null) throw new IllegalStateException("Vuelve a pulsar «Entrar»");
                HttpURLConnection c = (HttpURLConnection) new URL(base + "/app/redeem").openConnection();
                c.setInstanceFollowRedirects(false);
                c.setConnectTimeout(10000);
                c.setReadTimeout(15000);
                c.setRequestMethod("POST");
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/json");
                byte[] body = new JSONObject().put("code", code).put("verifier", verifier).toString().getBytes(StandardCharsets.UTF_8);
                try (OutputStream o = c.getOutputStream()) { o.write(body); }
                int st = c.getResponseCode();
                String txt;
                try (InputStream in = st < 400 ? c.getInputStream() : c.getErrorStream(); Scanner s = new Scanner(in, "UTF-8").useDelimiter("\\A")) {
                    txt = s.hasNext() ? s.next() : "";
                }
                JSONObject j = new JSONObject(txt.isEmpty() ? "{}" : txt);
                if (st != 200) throw new IllegalStateException(j.optString("error", "Error " + st));
                JSONArray ck = j.getJSONArray("cookies");
                long maxAge = j.optLong("maxAge", 43200);
                CookieManager cm = CookieManager.getInstance();
                for (int i = 0; i < ck.length(); i++) {
                    JSONObject o = ck.getJSONObject(i);
                    cm.setCookie(base, o.getString("name") + "=" + o.getString("value")
                            + "; Path=/; Max-Age=" + maxAge + "; Secure; HttpOnly; SameSite=Lax");
                }
                cm.flush();
                ok = true;
                msg = null;
            } catch (Exception e) {
                if (e.getMessage() != null && !(e instanceof java.io.IOException)) msg = e.getMessage();
                else if (e instanceof java.io.IOException) msg = "Sin conexión con el servidor";
            }
            final boolean fOk = ok;
            final String fMsg = msg;
            a.runOnUiThread(() -> done.run(fOk, fMsg));
        }).start();
    }

    private static byte[] sha256(String s) {
        try { return MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.US_ASCII)); }
        catch (Exception e) { throw new RuntimeException(e); }
    }

    private static String b64(byte[] b) {
        return Base64.encodeToString(b, Base64.URL_SAFE | Base64.NO_PADDING | Base64.NO_WRAP);
    }
}

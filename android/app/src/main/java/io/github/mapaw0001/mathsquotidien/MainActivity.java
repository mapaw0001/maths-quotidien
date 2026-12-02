package io.github.mapaw0001.mathsquotidien;

import android.Manifest;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.ViewGroup;
import android.webkit.JavascriptInterface;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Maths Quotidien : la « boîte » de l'appli.
 * Les fichiers de l'appli sont DANS l'APK (dossier assets/site). Ils sont servis à la page web par
 * shouldInterceptRequest, sous une adresse https fictive (appassets.androidplatform.net) : la page est dans un
 * « contexte sécurisé » (le déchiffrement WebCrypto marche) et rien d'autre n'est lu sur le téléphone.
 * Les cours ne sont PAS dans l'APK : la page les télécharge avec le QR code (clé + jeton), puis les garde sur le téléphone.
 */
public class MainActivity extends Activity {

    static final String HOST = "appassets.androidplatform.net";
    static final String ASSET_PREFIX = "/assets/site/";
    static final String START = "https://" + HOST + ASSET_PREFIX + "app/index.html";
    /** Adresse FIXE de la nouvelle version (jamais lue depuis internet : pas de redirection possible par un fichier distant). */
    static final String APK_URL = "https://github.com/mapaw0001/maths-quotidien/releases/latest/download/maths-quotidien.apk";

    static final Pattern KEY = Pattern.compile("[A-Za-z0-9_-]{20,80}");
    static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9_]{30,200}");

    /**
     * « Passage de relais » : la page du QR code (dans le navigateur) pose « mathsq-pair|clé|jeton|heure » dans le presse-papiers quand on
     * appuie sur « Ouvrir l'appli ». Après l'installation, l'appli le lit UNE fois à sa première ouverture (donc sans second scan),
     * puis le vide. Valable 1 heure. Rien d'autre du presse-papiers n'est lu ni gardé.
     */
    static final Pattern PAIR = Pattern.compile("mathsq-pair\\|([A-Za-z0-9_-]{20,80})\\|([A-Za-z0-9_]{30,200})\\|([0-9]{9,11})");
    static final long PAIR_TTL_S = 3600L;

    /** La page ne peut parler qu'à elle-même, à api.github.com (cours) et au site public (numéro de version) : limite les fuites si une page était piégée. */
    static final String CSP = "default-src 'self'; script-src 'self' 'unsafe-inline'; style-src 'self' 'unsafe-inline'; img-src 'self' data: blob:; font-src 'self' data:; "
            + "connect-src 'self' https://api.github.com https://mapaw0001.github.io; object-src 'none'; base-uri 'none'; form-action 'none'; frame-src 'none'";

    private WebView web;
    private static final int REQ_NOTIF = 7;
    /** Dernier couple clé + jeton donné à la page (évite de recharger deux fois le même lien : intent puis presse-papiers). */
    private String lastPair = "";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        web = new WebView(this);
        web.setBackgroundColor(Color.parseColor("#070B12"));
        setContentView(web);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        s.setSupportZoom(false);
        s.setBuiltInZoomControls(false);
        s.setUserAgentString(s.getUserAgentString() + " MQApp/1");

        Reminder.createChannel(this);
        web.addJavascriptInterface(new Bridge(), "AndroidMQ");
        web.setWebViewClient(new Client());
        String first = urlFor(getIntent());
        if (first.indexOf('#') >= 0) lastPair = first.substring(first.indexOf('#'));
        web.loadUrl(first);
        setIntent(new Intent());
    }

    /** Lien du QR code ouvert depuis le navigateur : mathsq://open?k=…&t=… → on le donne à la page (après le « # »). */
    private String urlFor(Intent it) {
        Uri d = it == null ? null : it.getData();
        if (d != null && "mathsq".equals(d.getScheme())) {
            String k = d.getQueryParameter("k");
            String t = d.getQueryParameter("t");
            if (k != null && t != null && KEY.matcher(k).matches() && TOKEN.matcher(t).matches()) {
                return START + "#k=" + k + "&t=" + t;
            }
        }
        return START;
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (web != null) {
            String u = urlFor(intent);
            if (u.indexOf('#') >= 0) {                     // seulement un vrai lien de QR code (clé + jeton valides)
                lastPair = u.substring(u.indexOf('#'));
                web.loadUrl(u);
            }
        }
        setIntent(new Intent());
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        if (web != null && web.canGoBack()) {
            web.goBack();
        } else {
            super.onBackPressed();
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus && web != null) {
            takePairing();
            web.postDelayed(new Runnable() {
                @Override
                public void run() {
                    takePairing();         // certains téléphones refusent la lecture dans la toute première fraction de seconde
                }
            }, 500);
        }
    }

    /** Si la page du QR code a laissé un code valable dans le presse-papiers : on le prend, on le vide, et on charge les cours. */
    private void takePairing() {
        if (web == null) return;
        String[] p = readPairing();
        if (p == null) return;
        clearClipboard();
        String frag = "#k=" + p[0] + "&t=" + p[1];
        if (frag.equals(lastPair)) return;             // déjà donné par le lien ouvert depuis le navigateur
        lastPair = frag;
        web.loadUrl(START + frag);
    }

    /** Rend {clé, jeton} si le presse-papiers contient un code de passage de relais valable (et de moins d'1 h), sinon null. */
    private String[] readPairing() {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm == null || !cm.hasPrimaryClip()) return null;
            ClipData d = cm.getPrimaryClip();
            if (d == null || d.getItemCount() < 1) return null;
            CharSequence cs = d.getItemAt(0).coerceToText(this);
            if (cs == null) return null;
            String s = cs.toString().trim();
            if (s.length() > 400) return null;
            Matcher m = PAIR.matcher(s);
            if (!m.matches()) return null;
            long ts = Long.parseLong(m.group(3));
            long now = System.currentTimeMillis() / 1000L;
            if (ts > now + 300L || now - ts > PAIR_TTL_S) {
                clearClipboard();                        // code périmé : on ne le laisse pas traîner
                return null;
            }
            return new String[] { m.group(1), m.group(2) };
        } catch (RuntimeException e) {
            return null;
        }
    }

    private void clearClipboard() {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm == null) return;
            if (Build.VERSION.SDK_INT >= 28) cm.clearPrimaryClip();
            else cm.setPrimaryClip(ClipData.newPlainText("", ""));
        } catch (RuntimeException e) {
            // rien à faire
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        Reminder.foreground = true;
        if (web != null) {
            web.onResume();
            tellPage();
        }
    }

    /** Retour sur l'appli (ou réponse à la demande de notifications) : la page refait le point sur la séance du jour. */
    private void tellPage() {
        if (web != null) web.evaluateJavascript("window.dispatchEvent(new Event('mq-resume'))", null);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_NOTIF) tellPage();
    }

    /** « granted » (autorisées), « ask » (on peut encore demander), « denied » (bloquées : seulement via les Réglages). */
    private String notifStateNow() {
        if (Reminder.canNotify(this)) return "granted";
        if (Build.VERSION.SDK_INT < 33) return "denied";                       // coupées à la main dans les Réglages
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return "denied";
        SharedPreferences p = getSharedPreferences(Reminder.PREFS, MODE_PRIVATE);
        if (!p.getBoolean("asked", false)) return "ask";
        return shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS) ? "ask" : "denied";
    }

    @Override
    protected void onPause() {
        Reminder.foreground = false;
        if (web != null) web.onPause();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        if (web != null) {
            web.removeJavascriptInterface("AndroidMQ");
            if (web.getParent() instanceof ViewGroup) ((ViewGroup) web.getParent()).removeView(web);
            web.destroy();
            web = null;
        }
        super.onDestroy();
    }

    /** Ouvre un lien https dans le navigateur du téléphone (jamais dans la page de l'appli). */
    private void openExternal(Uri u) {
        if (u == null || !"https".equals(u.getScheme())) return;
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, u);
            i.addCategory(Intent.CATEGORY_BROWSABLE);
            startActivity(i);
        } catch (ActivityNotFoundException e) {
            // pas de navigateur : rien à faire
        }
    }

    private static String mime(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        if (n.endsWith(".html")) return "text/html";
        if (n.endsWith(".js")) return "text/javascript";
        if (n.endsWith(".css")) return "text/css";
        if (n.endsWith(".json")) return "application/json";
        if (n.endsWith(".webmanifest")) return "application/manifest+json";
        if (n.endsWith(".png")) return "image/png";
        if (n.endsWith(".svg")) return "image/svg+xml";
        if (n.endsWith(".woff2")) return "font/woff2";
        if (n.endsWith(".txt")) return "text/plain";
        return "application/octet-stream";
    }

    private static boolean isText(String mime) {
        return mime.startsWith("text/") || mime.endsWith("json") || mime.endsWith("svg+xml");
    }

    private WebResourceResponse notFound() {
        return new WebResourceResponse("text/plain", "utf-8", 404, "Not Found",
                new HashMap<String, String>(), new ByteArrayInputStream(new byte[0]));
    }

    /** Sert un fichier de l'APK (assets/site/…) à la page. Refuse tout ce qui sort de ce dossier. */
    private WebResourceResponse serve(Uri u) {
        String p = u.getPath();
        if (p == null || !p.startsWith(ASSET_PREFIX) || p.contains("..") || p.contains("\\")) return notFound();
        if (p.endsWith("/")) p = p + "index.html";
        String rel = p.substring("/assets/".length());   // « site/app/index.html »
        try {
            InputStream in = getAssets().open(rel);
            String m = mime(rel);
            Map<String, String> h = new HashMap<String, String>();
            h.put("Cache-Control", "no-cache");
            if (m.equals("text/html")) h.put("Content-Security-Policy", CSP);
            return new WebResourceResponse(m, isText(m) ? "utf-8" : null, 200, "OK", h, in);
        } catch (IOException e) {
            return notFound();
        }
    }

    private class Client extends WebViewClient {
        @Override
        public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
            Uri u = request.getUrl();
            if (!HOST.equals(u.getHost()) || !"https".equals(u.getScheme())) return null;   // api.github.com, github.io : réseau normal
            if (!"GET".equalsIgnoreCase(request.getMethod())) return notFound();
            return serve(u);
        }

        @Override
        public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
            recreate();                                                                       // Android a arrêté le moteur web (mémoire) : on repart proprement
            return true;
        }

        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            Uri u = request.getUrl();
            if (HOST.equals(u.getHost()) && "https".equals(u.getScheme())) return false;   // pages de l'appli
            openExternal(u);                                                                   // tout le reste : navigateur
            return true;
        }
    }

    /** Pont vers la page : télécharger la nouvelle appli (adresse fixée ci-dessus) et gérer le rappel du soir. */
    public class Bridge {
        /**
         * Programme LE rappel (remplace le précédent). at = moment en millisecondes, hour = heure du profil (0 à 23) pour les jours
         * suivants, text = phrase affichée. Tout est revérifié côté Java (moment dans les 8 jours, texte nettoyé et court).
         */
        @JavascriptInterface
        public void setReminder(String at, String hour, String text) {
            long t;
            int h;
            try {
                t = Long.parseLong(at == null ? "" : at.trim());
                h = Integer.parseInt(hour == null ? "" : hour.trim());
            } catch (NumberFormatException e) {
                return;
            }
            Context c = getApplicationContext();
            Reminder.clearShown(c);                                                    // l'appli est ouverte : l'ancien rappel affiché disparaît
            Reminder.schedule(c, t, h, text);
        }

        /** Séance du jour faite : plus de rappel. */
        @JavascriptInterface
        public void cancelReminder() {
            Reminder.cancel(getApplicationContext());
        }

        @JavascriptInterface
        public String notifState() {
            return notifStateNow();
        }

        /** Notifications bloquées : ouvre la page des réglages de notifications de l'appli (rien d'autre). */
        @JavascriptInterface
        public void openNotifSettings() {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    try {
                        Intent i;
                        if (Build.VERSION.SDK_INT >= 26) {
                            i = new Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS);
                            i.putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, getPackageName());
                        } else {
                            i = new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName()));
                        }
                        startActivity(i);
                    } catch (ActivityNotFoundException e) {
                        // pas de page de réglages : rien à faire
                    }
                }
            });
        }

        /** Android 13+ : affiche la demande d'autorisation (une seule fois tant que l'utilisateur ne refuse pas). */
        @JavascriptInterface
        public void askNotif() {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    if (Build.VERSION.SDK_INT < 33 || !"ask".equals(notifStateNow())) return;
                    getSharedPreferences(Reminder.PREFS, MODE_PRIVATE).edit().putBoolean("asked", true).apply();
                    requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIF);
                }
            });
        }

        @JavascriptInterface
        public void downloadApp() {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    openExternal(Uri.parse(APK_URL));
                }
            });
        }
    }
}

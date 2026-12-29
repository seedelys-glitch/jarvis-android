package fr.jabran.jarvis;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.text.InputType;
import android.view.HapticFeedbackConstants;
import android.view.ViewGroup;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.Locale;
import java.lang.ref.WeakReference;

/**
 * Jarvis pour Android.
 * - Avec le PC (Wi-Fi maison ou Tailscale) : pilote Jarvis comme sur le PC.
 * - Sans le PC (éteint, en 4G) : prix du gold, actus de Trump traduites, annonces, prières,
 *   discussion avec l'IA : Gemini, Grok, DeepSeek, Groq ou Claude (clés rangées dans le téléphone ;
 *   si une IA ne répond pas, la suivante prend le relais).
 * - Rallume le PC à distance (Wake-on-LAN).
 */
public class MainActivity extends Activity {

    private static final int PC_PORT = 8765;
    private static final String CLAUDE_MODEL = "claude-sonnet-5-5";
    private static final String CLAUDE_FALLBACK = "claude-haiku-5-5";

    // IA du téléphone : identifiant (préférences « cle_<id> »), nom affiché
    private static final String[] IA_IDS = {"gemini", "grok", "deepseek", "groq", "claude"};
    private static final String[] IA_NOMS = {"Gemini", "Grok", "DeepSeek", "Groq", "Claude"};

    private WebView web;
    private SharedPreferences prefs;
    private TextToSpeech tts;
    private boolean ttsReady = false;
    private SpeechRecognizer recognizer;
    private ValueCallback<Uri[]> fileCallback;   // choix d'une image (bouton photo de la page)
    private static final int PICK_IMAGE = 42;
    private static final int PHOTO_WIDGET = 43;   // bouton Photo du petit widget (JarvisMini)
    private String widgetEnAttente = null;        // « modes » arrivé avant la fin du chargement de la page
    private String photoEnAttente = null;         // photo du widget arrivée avant la fin du chargement

    // « Eh Jarvis » (EcouteJarvis.java) : la commande entendue arrive ici, même appli derrière le GPS
    static final String EXTRA_VOIX = "voix";
    static final String EXTRA_VENIR = "venir";   // « Jarvis, viens » : juste passer devant
    private static WeakReference<MainActivity> instance = new WeakReference<>(null);
    private boolean pageChargee = false;
    private String voixEnAttente = null;     // commande arrivée avant la fin du chargement de la page
    private boolean ouverteParLaVoix = false; // ouverte toute seule par « Eh Jarvis » : on se remet derrière après
    private int parolesEnCours = 0;           // réponses encore à dire
    private boolean tourVocal = false;        // une commande vocale attend la fin de sa réponse
    private boolean tourAnnonce = false;      // la page a envoyé toute la réponse à dire

    static MainActivity vivante() { return instance.get(); }

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences("jarvis", MODE_PRIVATE);
        migrerCles();
        instance = new WeakReference<>(this);
        noterPlantages();

        web = new WebView(this);
        web.setBackgroundColor(Color.parseColor("#050102"));
        web.setLayoutParams(new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(web);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        // taille du texte choisie dans les réglages du téléphone (accessibilité), jusqu'à 160 %
        s.setTextZoom(Math.round(Math.min(1.6f, getResources().getConfiguration().fontScale) * 100));
        web.addJavascriptInterface(new Bridge(), "JarvisAndroid");
        web.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                pageChargee = true;
                if (widgetEnAttente != null) { String w = widgetEnAttente; widgetEnAttente = null; widgetVersPage(w); }
                if (photoEnAttente != null) { String u = photoEnAttente; photoEnAttente = null; envoyerPhotoPage(u); }
                if (voixEnAttente != null) { String c = voixEnAttente; voixEnAttente = null; commandeVocale(c); }
            }
        });
        // Bouton photo de la page : galerie (captures TradingView, photos) ou appareil photo (idée GitHub 39).
        // Le bouton « Qu'est-ce que je regarde ? » demande l'appareil photo directement (capture).
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onConsoleMessage(android.webkit.ConsoleMessage m) {
                android.util.Log.i("JarvisPage", m.message());
                return true;
            }

            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback,
                                             FileChooserParams params) {
                if (fileCallback != null) fileCallback.onReceiveValue(null);
                fileCallback = callback;
                Intent camera = new Intent(android.provider.MediaStore.ACTION_IMAGE_CAPTURE);
                camera.putExtra(android.provider.MediaStore.EXTRA_OUTPUT, PhotoProvider.URI);
                camera.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
                PhotoProvider.fichier(MainActivity.this).delete();
                Intent choix;
                // 6.4 (23/12) : la page L'équipe accepte aussi les vidéos, et plusieurs fichiers d'un coup
                boolean video = false;
                if (params != null && params.getAcceptTypes() != null) {
                    for (String t : params.getAcceptTypes()) if (t != null && t.contains("video")) video = true;
                }
                if (params != null && params.isCaptureEnabled()) {
                    choix = camera;
                } else {
                    Intent i = new Intent(Intent.ACTION_GET_CONTENT);
                    i.addCategory(Intent.CATEGORY_OPENABLE);
                    if (video) {
                        i.setType("*/*");
                        i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"image/*", "video/*"});
                    } else {
                        i.setType("image/*");
                    }
                    if (params != null && params.getMode() == FileChooserParams.MODE_OPEN_MULTIPLE) {
                        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                    }
                    choix = Intent.createChooser(i, video ? "Photo ou vidéo" : "Image à analyser");
                    choix.putExtra(Intent.EXTRA_INITIAL_INTENTS, video
                            ? new Intent[]{camera, new Intent(android.provider.MediaStore.ACTION_VIDEO_CAPTURE)}
                            : new Intent[]{camera});
                }
                try {
                    startActivityForResult(choix, PICK_IMAGE);
                } catch (Exception e) {
                    fileCallback = null;
                    return false;
                }
                return true;
            }
        });

        // 6.8 (29/12) : « ⬇ » sous une pièce jointe de L'équipe (photo, image créée par une IA, document)
        web.setDownloadListener((url, agent, disposition, mime, taille) -> telecharger(url));

        tts = new TextToSpeech(this, status -> {
            if (status == TextToSpeech.SUCCESS) {
                tts.setLanguage(Locale.FRANCE);
                tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                    @Override public void onStart(String id) { }
                    @Override public void onDone(String id) { paroleFinie(); }
                    @Override public void onError(String id) { paroleFinie(); }
                    @Override public void onStop(String id, boolean interrupted) { paroleFinie(); }
                });
                ttsReady = true;
            }
        });

        ArrayList<String> droits = new ArrayList<>();
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            droits.add(Manifest.permission.RECORD_AUDIO);
        }
        if (android.os.Build.VERSION.SDK_INT >= 33
                && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) {
            droits.add("android.permission.POST_NOTIFICATIONS");   // la petite notification « Jarvis t'écoute »
        }
        if (!droits.isEmpty()) requestPermissions(droits.toArray(new String[0]), 1);
        lireIntent(getIntent());

        web.loadUrl("file:///android_asset/mobile.html");
        if (prefs.getString("code", "").isEmpty() && !aUneCle()) {
            showSettings();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode == PHOTO_WIDGET) {
            if (resultCode == RESULT_OK) {
                Uri u = data != null ? data.getData() : null;
                if (u == null && PhotoProvider.fichier(this).length() > 0) u = PhotoProvider.URI;
                if (u != null) photoVersPage(u);
            }
            return;
        }
        if (requestCode == PICK_IMAGE) {
            if (fileCallback != null) {
                Uri[] choisi = WebChromeClient.FileChooserParams.parseResult(resultCode, data);
                // 28/12 : avec « plusieurs fichiers », la galerie Samsung rend la photo dans ClipData (getData() vide) :
                // parseResult ne la voyait pas, donc rien ne partait dans L'équipe.
                if (resultCode == RESULT_OK && data != null && data.getClipData() != null && data.getClipData().getItemCount() > 0) {
                    android.content.ClipData cd = data.getClipData();
                    Uri[] liste = new Uri[cd.getItemCount()];
                    for (int k = 0; k < liste.length; k++) liste[k] = cd.getItemAt(k).getUri();
                    choisi = liste;
                }
                java.io.File photo = PhotoProvider.fichier(this);
                if ((choisi == null || choisi.length == 0) && resultCode == RESULT_OK && photo.length() > 0) {
                    choisi = new Uri[]{PhotoProvider.URI};   // photo prise avec l'appareil photo
                }
                fileCallback.onReceiveValue(choisi);
                fileCallback = null;
            }
            return;
        }
        super.onActivityResult(requestCode, resultCode, data);
    }

    /** Si l'appli plante, la cause est gardée et montrée au lancement suivant (pour la corriger). */
    /** 6.8 (29/12) : range une pièce jointe de L'équipe dans Téléchargements/Jarvis (jamais un fichier d'un autre site). */
    private void telecharger(String url) {
        if (!Telechargement.accepte(url)) {
            android.widget.Toast.makeText(this, "Téléchargement refusé : ce n'est pas un fichier de L'équipe.",
                    android.widget.Toast.LENGTH_LONG).show();
            return;
        }
        String nom = Telechargement.nom(url);
        android.widget.Toast.makeText(this, "Téléchargement de " + nom + "…", android.widget.Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            String fin;
            try {
                enregistrer(url, nom, Telechargement.type(nom));
                fin = "Enregistré dans Téléchargements/Jarvis : " + nom;
            } catch (Exception e) {
                fin = "Pas pu télécharger " + nom + " (" + e.getMessage() + ")";
            }
            String message = fin;
            runOnUiThread(() -> android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_LONG).show());
        }).start();
    }

    private void enregistrer(String url, String nom, String type) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(10000);
        c.setReadTimeout(60000);
        android.net.Uri cible = null;
        java.io.File fichier = null;
        try {
            if (c.getResponseCode() != 200) throw new java.io.IOException("le PC répond " + c.getResponseCode());
            if (c.getContentLengthLong() > Telechargement.TAILLE_MAX) throw new java.io.IOException("trop lourd");
            OutputStream out;
            if (android.os.Build.VERSION.SDK_INT >= 29) {
                android.content.ContentValues v = new android.content.ContentValues();
                v.put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, nom);
                v.put(android.provider.MediaStore.MediaColumns.MIME_TYPE, type);
                v.put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH,
                        android.os.Environment.DIRECTORY_DOWNLOADS + "/Jarvis");
                v.put(android.provider.MediaStore.MediaColumns.IS_PENDING, 1);
                cible = getContentResolver().insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
                if (cible == null) throw new java.io.IOException("pas de place");
                out = getContentResolver().openOutputStream(cible);
            } else {
                java.io.File d = new java.io.File(getExternalFilesDir(android.os.Environment.DIRECTORY_DOWNLOADS), "Jarvis");
                if (!d.isDirectory() && !d.mkdirs()) throw new java.io.IOException("pas de dossier");
                fichier = new java.io.File(d, nom);
                out = new java.io.FileOutputStream(fichier);
            }
            if (out == null) throw new java.io.IOException("pas de place");
            long total = 0;
            try (InputStream in = c.getInputStream(); OutputStream o = out) {
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) {
                    total += n;
                    if (total > Telechargement.TAILLE_MAX) throw new java.io.IOException("trop lourd");
                    o.write(buf, 0, n);
                }
            }
            if (cible != null) {
                android.content.ContentValues fini = new android.content.ContentValues();
                fini.put(android.provider.MediaStore.MediaColumns.IS_PENDING, 0);
                getContentResolver().update(cible, fini, null, null);
                cible = null;   // gardé
            }
            fichier = null;
        } finally {
            c.disconnect();
            if (cible != null) getContentResolver().delete(cible, null, null);   // raté : pas de fichier à moitié
            if (fichier != null) //noinspection ResultOfMethodCallIgnored
                fichier.delete();
        }
    }

    private void noterPlantages() {
        java.io.File f = new java.io.File(getFilesDir(), "plantage.txt");
        Thread.UncaughtExceptionHandler avant = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((t, e) -> {
            try (java.io.PrintWriter w = new java.io.PrintWriter(f, "UTF-8")) {
                w.println("Android " + android.os.Build.VERSION.RELEASE + ", " + android.os.Build.MODEL + ", fil " + t.getName());
                e.printStackTrace(w);
            } catch (Exception ignored) { }
            if (avant != null) avant.uncaughtException(t, e);
        });
        if (f.isFile()) {
            String txt = "";
            try { txt = new String(java.nio.file.Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8); } catch (Exception ignored) { }
            f.delete();
            if (txt.length() > 1500) txt = txt.substring(0, 1500);
            new AlertDialog.Builder(this).setTitle("L'appli a planté la dernière fois")
                    .setMessage("Fais une capture d'écran de ce message et envoie-la à Claude :\n\n" + txt)
                    .setPositiveButton("OK", null).show();
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        EcouteJarvis.demarrer(this);   // micro autorisé : « Eh Jarvis » démarre
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        lireIntent(intent);
    }

    /** Ouverte par « Eh Jarvis » : par-dessus l'écran verrouillé, et la commande part tout de suite. */
    private void lireIntent(Intent i) {
        String widget = i != null ? i.getStringExtra(JarvisMini.EXTRA_WIDGET) : null;
        if (widget != null) {   // 23/12 : petit widget « Parler · Photo · Modes »
            i.removeExtra(JarvisMini.EXTRA_WIDGET);
            if ("photo".equals(widget)) photoDuWidget(); else widgetVersPage(widget);
            return;
        }
        if (i != null && i.getBooleanExtra(EXTRA_VENIR, false)) {
            i.removeExtra(EXTRA_VENIR);
            ouverteParLaVoix = true;
            if (android.os.Build.VERSION.SDK_INT >= 27) { setShowWhenLocked(true); setTurnScreenOn(true); }
            return;
        }
        String cmd = i != null ? i.getStringExtra(EXTRA_VOIX) : null;
        if (cmd == null || cmd.isEmpty()) return;
        i.removeExtra(EXTRA_VOIX);
        ouverteParLaVoix = true;
        if (android.os.Build.VERSION.SDK_INT >= 27) { setShowWhenLocked(true); setTurnScreenOn(true); }
        commandeVocale(cmd);
    }

    private void widgetVersPage(String quoi) {
        if (!pageChargee) { widgetEnAttente = quoi; return; }
        web.evaluateJavascript("window.__widget && window.__widget(" + JSONObject.quote(quoi) + ")", null);
    }

    /** Bouton Photo du widget : appareil photo ou galerie, puis la photo (réduite à 1600 px) va à la page. */
    private void photoDuWidget() {
        Intent camera = new Intent(android.provider.MediaStore.ACTION_IMAGE_CAPTURE);
        camera.putExtra(android.provider.MediaStore.EXTRA_OUTPUT, PhotoProvider.URI);
        camera.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
        PhotoProvider.fichier(this).delete();
        Intent galerie = new Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*");
        Intent choix = Intent.createChooser(galerie, "Photo pour Jarvis");
        choix.putExtra(Intent.EXTRA_INITIAL_INTENTS, new Intent[]{camera});
        try { startActivityForResult(choix, PHOTO_WIDGET); } catch (Exception ignored) { }
    }

    private void envoyerPhotoPage(String url) {
        web.evaluateJavascript("window.__photoWidget && window.__photoWidget(" + JSONObject.quote(url) + ")", null);
    }

    private void photoVersPage(Uri uri) {
        new Thread(() -> {
            try {
                android.content.ContentResolver cr = getContentResolver();
                android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
                o.inJustDecodeBounds = true;
                try (java.io.InputStream in = cr.openInputStream(uri)) { android.graphics.BitmapFactory.decodeStream(in, null, o); }
                int ech = 1;
                while (Math.max(o.outWidth, o.outHeight) / (ech * 2) >= 1600) ech *= 2;
                o = new android.graphics.BitmapFactory.Options();
                o.inSampleSize = ech;
                android.graphics.Bitmap b;
                try (java.io.InputStream in = cr.openInputStream(uri)) { b = android.graphics.BitmapFactory.decodeStream(in, null, o); }
                if (b == null) return;
                java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
                b.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, out);
                String url = "data:image/jpeg;base64," + android.util.Base64.encodeToString(out.toByteArray(), android.util.Base64.NO_WRAP);
                runOnUiThread(() -> { if (pageChargee) envoyerPhotoPage(url); else photoEnAttente = url; });
            } catch (Exception e) {
                android.util.Log.w("JarvisWidget", "photo du widget : " + e);
            }
        }, "photo-widget").start();
    }

    // ------------------------------------------------------------------ « Eh Jarvis » : appelé par EcouteJarvis
    /** Une commande dite après « Jarvis » : traitée comme si tu l'avais tapée (PC s'il répond, sinon IA du téléphone). */
    void commandeVocale(String cmd) {
        runOnUiThread(() -> {
            if (!pageChargee) { voixEnAttente = cmd; return; }
            android.util.Log.i("JarvisReveil", "commande vocale vers la page : " + cmd);
            synchronized (MainActivity.this) { tourVocal = true; tourAnnonce = false; }
            web.evaluateJavascript("window.__voix ? window.__voix(" + JSONObject.quote(cmd) + ") : JarvisAndroid.tourFini()", null);
        });
    }

    /** Petite phrase dite par l'écoute (« Avec plaisir. »). */
    void direVoix(String texte) {
        runOnUiThread(() -> {
            if (ttsReady) tts.speak(texte, TextToSpeech.QUEUE_ADD, null, "v" + System.nanoTime());
            web.evaluateJavascript("window.__dire && window.__dire(" + JSONObject.quote(texte) + ")", null);
        });
    }

    /** Phrase de l'écoute elle-même (« Oui, je suis là. ») : l'écoute reprend quand elle est dite. */
    void direPuisEcoute(String texte) {
        runOnUiThread(() -> {
            web.evaluateJavascript("window.__dire && window.__dire(" + JSONObject.quote(texte) + ")", null);
            synchronized (MainActivity.this) { tourVocal = true; tourAnnonce = true; }
            if (ttsReady) {
                synchronized (MainActivity.this) { parolesEnCours++; }
                if (tts.speak(texte, TextToSpeech.QUEUE_ADD, null, "j" + System.nanoTime()) != TextToSpeech.SUCCESS) paroleFinie();
            } else {
                synchronized (MainActivity.this) { tourVocal = false; }
                EcouteJarvis.finDuTour();
            }
        });
    }

    /** « C'est bon, tu peux partir » : l'appli se remet derrière, quelle que soit la façon dont elle a été ouverte. */
    void partir() {
        runOnUiThread(() -> {
            ouverteParLaVoix = false;
            if (android.os.Build.VERSION.SDK_INT >= 27) { setShowWhenLocked(false); setTurnScreenOn(false); }
            moveTaskToBack(true);
        });
    }

    /** La discussion à la voix est finie : si l'appli s'était ouverte toute seule, elle se remet derrière. */
    void finConversationVocale() {
        runOnUiThread(() -> {
            if (ouverteParLaVoix) {
                ouverteParLaVoix = false;
                if (android.os.Build.VERSION.SDK_INT >= 27) { setShowWhenLocked(false); setTurnScreenOn(false); }
                moveTaskToBack(true);
            }
        });
    }

    private synchronized void paroleFinie() {
        if (parolesEnCours > 0) parolesEnCours--;
        if (parolesEnCours == 0 && tourVocal && tourAnnonce) {
            tourVocal = false;
            EcouteJarvis.finDuTour();
        }
    }

    @Override
    protected void onDestroy() {
        if (instance.get() == this) instance = new WeakReference<>(null);
        if (tts != null) tts.shutdown();
        if (recognizer != null) recognizer.destroy();
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        // Retour : ferme d'abord la feuille ouverte dans la page, sinon l'appli passe derrière
        web.evaluateJavascript("window.__retour ? window.__retour() : false", r -> {
            if (!"true".equals(r)) moveTaskToBack(true);
        });
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (web != null) web.evaluateJavascript("window.__app && window.__app(false)", null);
    }

    @Override
    protected void onResume() {
        super.onResume();
        EcouteJarvis.demarrer(this);   // Android n'autorise le micro en continu que s'il démarre appli ouverte
        if (web != null) web.evaluateJavascript("window.__app && window.__app(true)", null);
    }

    // ------------------------------------------------------------------ réglages
    private EditText field(LinearLayout box, String label, String value, int type) {
        TextView t = new TextView(this);
        t.setText(label);
        t.setPadding(0, 18, 0, 0);
        box.addView(t);
        EditText e = new EditText(this);
        e.setInputType(type);
        e.setText(value);
        box.addView(e);
        return e;
    }

    /** Ancienne version : une seule clé dans « claude ». On la range dans la bonne case. */
    private void migrerCles() {
        String old = prefs.getString("claude", "");
        if (old.isEmpty()) return;
        String id = old.startsWith("sk-ant") ? "claude" : old.startsWith("AIza") ? "gemini"
                : old.startsWith("xai-") ? "grok" : old.startsWith("gsk_") ? "groq" : "gemini";
        SharedPreferences.Editor ed = prefs.edit().remove("claude");
        if (prefs.getString("cle_" + id, "").isEmpty()) ed.putString("cle_" + id, old);
        ed.apply();
    }

    private String cle(String id) {
        return prefs.getString("cle_" + id, "");
    }

    private boolean aUneCle() {
        for (String id : IA_IDS) if (!cle(id).isEmpty()) return true;
        return false;
    }

    /** Ordre d'essai : l'IA préférée d'abord, puis les autres (Gemini gratuit en premier). */
    private ArrayList<String> ordreIA() {
        ArrayList<String> ordre = new ArrayList<>();
        String pref = prefs.getString("ia_pref", "auto");
        if (!"auto".equals(pref) && !cle(pref).isEmpty()) ordre.add(pref);
        // Automatique : Groq d'abord (la plus rapide, ~1 s, comme sur le PC), puis les autres
        for (String id : new String[]{"groq", "gemini", "grok", "deepseek", "claude"}) {
            if (!ordre.contains(id) && !cle(id).isEmpty()) ordre.add(id);
        }
        return ordre;
    }

    private static String nomIA(String id) {
        for (int i = 0; i < IA_IDS.length; i++) if (IA_IDS[i].equals(id)) return IA_NOMS[i];
        return id;
    }

    private void showSettings() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (20 * getResources().getDisplayMetrics().density);
        box.setPadding(pad, pad / 2, pad, 0);

        EditText ip = field(box, "Adresse du PC à la maison (ex : 192.168.1.209)",
                prefs.getString("ip", "192.168.1.209"),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        EditText ts = field(box, "Adresse Tailscale du PC (100.x.x.x) — pour la 4G",
                prefs.getString("tailscale", ""),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        EditText code = field(box, "Code de l'appli, 6 chiffres (devant le PC : « Jarvis, code de l'appli »)",
                prefs.getString("code", ""), InputType.TYPE_CLASS_NUMBER);
        // Une case par IA. La clé n'est jamais réaffichée : case vide = on garde l'ancienne.
        String[] aide = {
                "gratuite : aistudio.google.com > Get API key",
                "console.x.ai > API Keys",
                "platform.deepseek.com > API keys",
                "gratuite : console.groq.com > API Keys",
                "console.anthropic.com > API Keys"};
        EditText[] keys = new EditText[IA_IDS.length];
        for (int i = 0; i < IA_IDS.length; i++) {
            boolean ok = !cle(IA_IDS[i]).isEmpty();
            keys[i] = field(box, "Clé " + IA_NOMS[i] + (ok ? " : enregistrée ✓ (vide = la garder, « effacer » = la retirer)"
                            : " (" + aide[i] + ")"), "",
                    InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        }
        TextView tp = new TextView(this);
        tp.setText("IA à utiliser en premier (si elle ne répond pas, Jarvis passe à la suivante)");
        tp.setPadding(0, 18, 0, 0);
        box.addView(tp);
        String[] choix = new String[IA_IDS.length + 1];
        choix[0] = "Automatique";
        System.arraycopy(IA_NOMS, 0, choix, 1, IA_NOMS.length);
        Spinner pref = new Spinner(this);
        pref.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, choix));
        String actuel = prefs.getString("ia_pref", "auto");
        for (int i = 0; i < IA_IDS.length; i++) if (IA_IDS[i].equals(actuel)) pref.setSelection(i + 1);
        box.addView(pref);

        // Alertes TradingView du téléphone lues à voix haute (AlertesTradingView.java)
        android.widget.CheckBox alertes = new android.widget.CheckBox(this);
        boolean acces = accesNotifications();
        alertes.setText("Lire à voix haute les alertes TradingView du téléphone"
                + (acces ? "" : "\n(il faut d'abord autoriser Jarvis : bouton ci-dessous)"));
        alertes.setChecked(prefs.getBoolean(AlertesTradingView.PREF, true));
        alertes.setPadding(0, 18, 0, 0);
        box.addView(alertes);
        // 20/11 : trades de l'université (conversation Telegram « Jarvis Trades ») dits à voix haute
        android.widget.CheckBox trades = new android.widget.CheckBox(this);
        trades.setText("Dire à voix haute les entrées et sorties de trade de l'université (Telegram « Jarvis Trades »)");
        trades.setChecked(prefs.getBoolean(AnnoncesTrades.PREF, true));
        trades.setPadding(0, 12, 0, 0);
        box.addView(trades);
        if (!acces) {
            android.widget.Button autoriser = new android.widget.Button(this);
            autoriser.setText("Autoriser Jarvis à lire les notifications");
            autoriser.setOnClickListener(v -> {
                try {
                    startActivity(new Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));
                } catch (Exception ignored) { }
            });
            box.addView(autoriser);
        }

        // « Eh Jarvis » : réveil à la voix, mains libres (EcouteJarvis.java)
        android.widget.CheckBox reveil = new android.widget.CheckBox(this);
        reveil.setText("Me réveiller quand je dis « Eh Jarvis » (mains libres, tout reste dans le téléphone)");
        reveil.setChecked(EcouteJarvis.active(this));
        reveil.setPadding(0, 18, 0, 0);
        box.addView(reveil);
        if (android.os.Build.VERSION.SDK_INT >= 29 && !android.provider.Settings.canDrawOverlays(this)) {
            android.widget.Button ouvrir = new android.widget.Button(this);
            ouvrir.setText("Autoriser Jarvis à s'ouvrir tout seul (appli fermée)");
            ouvrir.setOnClickListener(v -> {
                try {
                    startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:" + getPackageName())));
                } catch (Exception ignored) { }
            });
            box.addView(ouvrir);
        }

        // Montre / écouteurs : les réponses en notification, avec « Répondre » à la voix (Montre.java)
        android.widget.CheckBox montre = new android.widget.CheckBox(this);
        montre.setText("Montre : ses réponses en notification (tu réponds à la voix depuis la montre)");
        montre.setChecked(Montre.active(this));
        montre.setPadding(0, 18, 0, 0);
        box.addView(montre);

        // Journal de la discussion à la voix : ce qu'il a entendu et répondu (pour l'améliorer avec Claude)
        android.widget.Button journal = new android.widget.Button(this);
        journal.setText("Envoyer mon journal vocal (ce que Jarvis a entendu et répondu)");
        journal.setOnClickListener(v -> {
            String t = EcouteJarvis.journalTexte(this);
            if (t.isEmpty()) { android.widget.Toast.makeText(this, "Le journal est vide pour l'instant.", android.widget.Toast.LENGTH_SHORT).show(); return; }
            Intent send = new Intent(Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(Intent.EXTRA_SUBJECT, "Journal vocal de Jarvis")
                    .putExtra(Intent.EXTRA_TEXT, "Journal vocal de Jarvis (téléphone)\n\n" + t);
            try { startActivity(Intent.createChooser(send, "Envoyer le journal")); } catch (Exception ignored) { }
        });
        box.addView(journal);

        if (!AppsTelephone.mainsLibresActif(this)) {
            android.widget.Button mains = new android.widget.Button(this);
            mains.setText("Activer « Jarvis mains libres » (ouvrir / fermer les applis à la voix)");
            mains.setOnClickListener(v -> {
                try { startActivity(new Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)); } catch (Exception ignored) { }
            });
            box.addView(mains);
        }

        android.widget.ScrollView sv = new android.widget.ScrollView(this);
        sv.addView(box);
        new AlertDialog.Builder(this)
                .setTitle("Réglages de Jarvis")
                .setView(sv)
                .setPositiveButton("Enregistrer", (d, w) -> {
                    SharedPreferences.Editor ed = prefs.edit()
                            .putString("ip", clean(ip.getText().toString()))
                            .putString("tailscale", clean(ts.getText().toString()))
                            .putString("code", code.getText().toString().trim());
                    for (int i = 0; i < IA_IDS.length; i++) {
                        String k = keys[i].getText().toString().trim();
                        if (k.equalsIgnoreCase("effacer")) ed.remove("cle_" + IA_IDS[i]);
                        else if (!k.isEmpty()) ed.putString("cle_" + IA_IDS[i], k);
                    }
                    int sel = pref.getSelectedItemPosition();
                    ed.putString("ia_pref", sel <= 0 ? "auto" : IA_IDS[sel - 1]);
                    ed.putBoolean(AlertesTradingView.PREF, alertes.isChecked());
                    ed.putBoolean(AnnoncesTrades.PREF, trades.isChecked());
                    ed.putBoolean(EcouteJarvis.PREF, reveil.isChecked());
                    ed.putBoolean(Montre.PREF, montre.isChecked());
                    ed.apply();
                    if (reveil.isChecked()) EcouteJarvis.demarrer(MainActivity.this);
                    else EcouteJarvis.arreter(MainActivity.this);
                    web.reload();
                })
                .setNegativeButton("Annuler", null)
                .show();
    }

    /** Jarvis a-t-il le droit de voir les notifications (pour les alertes TradingView) ? */
    private boolean accesNotifications() {
        String liste = android.provider.Settings.Secure.getString(getContentResolver(),
                "enabled_notification_listeners");
        return liste != null && liste.contains(getPackageName());
    }

    private static String clean(String v) {
        v = v.trim().replace("https://", "").replace("http://", "");
        if (v.contains("/")) v = v.substring(0, v.indexOf('/'));
        if (v.contains(":")) v = v.substring(0, v.indexOf(':'));
        return v;
    }

    // ------------------------------------------------------------------ réseau
    /** Vrai si le téléphone a une adresse Tailscale (100.64.0.0/10) : le VPN est allumé. */
    private static boolean tailscaleActif() {
        try {
            for (java.net.NetworkInterface ni : java.util.Collections.list(java.net.NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp()) continue;
                for (java.net.InetAddress a : java.util.Collections.list(ni.getInetAddresses())) {
                    byte[] b = a.getAddress();
                    if (b.length == 4 && (b[0] & 0xff) == 100 && (b[1] & 0xc0) == 64) return true;
                }
            }
        } catch (Exception ignored) { }
        return false;
    }

    private static boolean reachable(String ip, int port, int ms) {
        if (ip == null || ip.isEmpty()) return false;
        try (Socket so = new Socket()) {
            so.connect(new InetSocketAddress(ip, port), ms);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static String[] httpCall(String method, String url, JSONObject headers, String body,
                                     int timeoutMs) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setRequestMethod(method);
            c.setConnectTimeout(Math.min(timeoutMs, 10000));
            c.setReadTimeout(timeoutMs);
            if (headers != null) {
                Iterator<String> it = headers.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    c.setRequestProperty(k, headers.optString(k));
                }
            }
            if (body != null && !body.isEmpty() && !"GET".equals(method)) {
                c.setDoOutput(true);
                try (OutputStream os = c.getOutputStream()) {
                    os.write(body.getBytes(StandardCharsets.UTF_8));
                }
            }
            int code = c.getResponseCode();
            InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            if (in != null) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            }
            return new String[]{String.valueOf(code), bo.toString("UTF-8")};
        } catch (Exception e) {
            return new String[]{"0", String.valueOf(e.getMessage())};
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private void reply(String id, String status, String body) {
        String js = "window.__native(" + JSONObject.quote(id) + "," + status + "," + JSONObject.quote(body) + ")";
        runOnUiThread(() -> web.evaluateJavascript(js, null));
    }

    // ------------------------------------------------------------------ Wake-on-LAN
    private void sendMagicPacket(String mac, String broadcast) throws Exception {
        String[] hex = mac.replace("-", ":").split(":");
        byte[] macBytes = new byte[6];
        for (int i = 0; i < 6; i++) macBytes[i] = (byte) Integer.parseInt(hex[i], 16);
        byte[] packet = new byte[6 + 16 * 6];
        for (int i = 0; i < 6; i++) packet[i] = (byte) 0xFF;
        for (int i = 6; i < packet.length; i += 6) System.arraycopy(macBytes, 0, packet, i, 6);
        ArrayList<String> targets = new ArrayList<>();
        if (broadcast != null && !broadcast.isEmpty()) targets.add(broadcast);
        String ip = prefs.getString("ip", "");
        if (ip.contains(".")) targets.add(ip.substring(0, ip.lastIndexOf('.')) + ".255");
        targets.add("255.255.255.255");
        if (!ip.isEmpty()) targets.add(ip);
        try (DatagramSocket socket = new DatagramSocket()) {
            socket.setBroadcast(true);
            // depuis la 5G : vers la box (qui renvoie le port 9 au PC)
            String pub = prefs.getString("public_ip", "");
            if (!pub.isEmpty()) {
                try {
                    InetAddress box = InetAddress.getByName(pub);
                    for (int k = 0; k < 5; k++) socket.send(new DatagramPacket(packet, packet.length, box, 9));
                } catch (Exception ignored) { }
            }
            for (String t : targets) {
                try {
                    InetAddress addr = InetAddress.getByName(t);
                    for (int port : new int[]{9, 7}) {
                        for (int k = 0; k < 3; k++) {
                            socket.send(new DatagramPacket(packet, packet.length, addr, port));
                        }
                    }
                } catch (Exception ignored) { }
            }
        }
    }

    // ------------------------------------------------------------------ pont JavaScript
    private class Bridge {
        @JavascriptInterface
        public String code() {
            return prefs.getString("code", "");
        }

        @JavascriptInterface
        public boolean hasClaude() {
            return aUneCle();
        }

        /** Noms des IA disponibles, dans l'ordre d'essai (ex. « Grok, Gemini »). */
        @JavascriptInterface
        public String iaDispo() {
            StringBuilder sb = new StringBuilder();
            for (String id : ordreIA()) sb.append(sb.length() > 0 ? ", " : "").append(nomIA(id));
            return sb.toString();
        }

        @JavascriptInterface
        public void settings() {
            runOnUiThread(MainActivity.this::showSettings);
        }

        /** Renvoie l'adresse du PC joignable (Wi-Fi maison puis Tailscale), sinon "". */
        @JavascriptInterface
        public String findPc() {
            String ip = prefs.getString("ip", "");
            if (reachable(ip, PC_PORT, 1500)) {
                // à la maison : on retient l'adresse internet de la box (pour rallumer le PC depuis la 5G)
                new Thread(() -> {
                    String[] r = httpCall("GET", "https://api.ipify.org", null, "", 8000);
                    if ("200".equals(r[0]) && r[1].trim().matches("[0-9.]+")) {
                        prefs.edit().putString("public_ip", r[1].trim()).apply();
                    }
                }).start();
                return "http://" + ip + ":" + PC_PORT;
            }
            String ts = prefs.getString("tailscale", "");
            if (reachable(ts, PC_PORT, 2500)) return "http://" + ts + ":" + PC_PORT;
            // 12/11 : en 4G/5G, Tailscale met parfois plus de 2,5 s à se réveiller et l'appli passait « sans PC »
            // alors que le PC répondait. Si le VPN est actif sur le téléphone, on laisse une 2e chance, plus longue.
            if (!ts.isEmpty() && tailscaleActif() && reachable(ts, PC_PORT, 5000)) return "http://" + ts + ":" + PC_PORT;
            return "";
        }

        /** 24/11 : pourquoi le PC n'est pas joint, pour le dire clairement à Jabran.
         *  "vpn" = Tailscale n'est pas allumé sur le téléphone ; "adresse" = adresse Tailscale du PC pas encore connue ;
         *  "pc" = Tailscale marche sur le téléphone mais le PC ne répond pas (endormi, éteint ou Jarvis arrêté). */
        @JavascriptInterface
        public String pourquoiSansPc() {
            if (!tailscaleActif()) return "vpn";
            if (prefs.getString("tailscale", "").isEmpty()) return "adresse";
            return "pc";
        }

        /** Ouvre l'appli Tailscale du téléphone (pour l'allumer d'un geste). Faux si elle n'est pas installée. */
        @JavascriptInterface
        public boolean ouvrirTailscale() {
            Intent i = getPackageManager().getLaunchIntentForPackage("com.tailscale.ipn");
            if (i == null) return false;
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            runOnUiThread(() -> { try { startActivity(i); } catch (Exception ignored) { } });
            return true;
        }

        /** Même recherche que findPc, mais sans figer la page : la réponse revient dans window.__native. */
        @JavascriptInterface
        public void findPcAsync(String id) {
            new Thread(() -> reply(id, "200", findPc())).start();
        }

        /** Petite vibration au toucher (micro, boutons), si le téléphone l'autorise. */
        @JavascriptInterface
        public void haptic() {
            runOnUiThread(() -> web.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP));
        }

        /** Taille du texte réglée sur le téléphone (1 = normale). */
        @JavascriptInterface
        public float echelleTexte() {
            return getResources().getConfiguration().fontScale;
        }

        @JavascriptInterface
        public void http(String id, String method, String url, String headersJson, String body, int timeoutMs) {
            new Thread(() -> {
                JSONObject h = null;
                try { h = new JSONObject(headersJson); } catch (Exception ignored) { }
                String[] r = httpCall(method, url, h, body, timeoutMs);
                reply(id, r[0], r[1]);
            }).start();
        }

        /** IA en ligne avec les clés rangées dans le téléphone (jamais exposées à la page).
         *  Essaie l'IA préférée, puis les autres si elle ne répond pas.
         *  Réponse unifiée : {"text": "...", "ia": "Grok"} */
        @JavascriptInterface
        public void claude(String id, String messagesJson, String system, int maxTokens) {
            new Thread(() -> {
                ArrayList<String> ordre = ordreIA();
                if (ordre.isEmpty()) { reply(id, "401", "clé IA manquante"); return; }
                String[] r = {"0", "aucune IA n'a répondu"};
                StringBuilder echecs = new StringBuilder();
                for (String ia : ordre) {
                    try {
                        r = appelIA(ia, new JSONArray(messagesJson), system, maxTokens);
                    } catch (Exception e) {
                        r = new String[]{"0", String.valueOf(e.getMessage())};
                    }
                    if ("200".equals(r[0])) {
                        try { r[1] = new JSONObject(r[1]).put("ia", nomIA(ia)).toString(); } catch (Exception ignored) { }
                        reply(id, "200", r[1]);
                        return;
                    }
                    echecs.append(echecs.length() > 0 ? " ; " : "").append(nomIA(ia)).append(" (").append(r[0]).append(")");
                }
                reply(id, r[0], "aucune IA n'a répondu : " + echecs);
            }).start();
        }

        /** Analyse d'une image (JPEG en base64) par l'IA du téléphone, quand le PC est éteint.
         *  Clé Google -> Gemini (gratuit) ; clé Anthropic -> Claude. Réponse : {"text": "..."} */
        @JavascriptInterface
        public void vision(String id, String imageB64, String question, String system, int maxTokens) {
            new Thread(() -> {
                // Images : Gemini, Grok ou Claude (l'IA préférée d'abord si elle sait lire les images)
                ArrayList<String> ordre = new ArrayList<>();
                String pref = prefs.getString("ia_pref", "auto");
                if ("gemini".equals(pref) || "grok".equals(pref) || "claude".equals(pref)) ordre.add(pref);
                for (String ia : new String[]{"gemini", "grok", "claude"}) if (!ordre.contains(ia)) ordre.add(ia);
                String[] r = {"401", "pour les images, il faut une clé Gemini (gratuite), Grok ou Claude"};
                for (String ia : ordre) {
                    String k = cle(ia);
                    if (k.isEmpty()) continue;
                    try {
                        r = "claude".equals(ia) ? visionClaude(k, imageB64, question, system, maxTokens)
                          : "grok".equals(ia) ? visionGrok(k, imageB64, question, system, maxTokens)
                          : visionGemini(k, imageB64, question, system, maxTokens);
                    } catch (Exception e) {
                        r = new String[]{"0", String.valueOf(e.getMessage())};
                    }
                    if ("200".equals(r[0])) {
                        try { r[1] = new JSONObject(r[1]).put("ia", nomIA(ia)).toString(); } catch (Exception ignored) { }
                        break;
                    }
                }
                reply(id, r[0], r[1]);
            }).start();
        }

        @JavascriptInterface
        public void speak(String text) {
            if (tourVocal) {
                EcouteJarvis.journal("Jarvis : " + text);
                try { JarvisWidget.maj(getApplicationContext(), text); } catch (Exception ignored) { }
                try { Montre.reponse(getApplicationContext(), text); } catch (Exception ignored) { }
            }
            if (ttsReady) {
                synchronized (MainActivity.this) { parolesEnCours++; }
                if (tts.speak(text, TextToSpeech.QUEUE_ADD, null, "j" + System.nanoTime()) != TextToSpeech.SUCCESS) paroleFinie();
            }
        }

        /** La réponse à une commande vocale est envoyée à la voix : l'écoute reprend quand elle est dite. */
        @JavascriptInterface
        public void tourFini() {
            android.util.Log.i("JarvisReveil", "réponse envoyée à la voix (" + parolesEnCours + " phrase(s) en cours)");
            synchronized (MainActivity.this) {
                tourAnnonce = true;
                if (parolesEnCours == 0) {
                    tourVocal = false;
                    EcouteJarvis.finDuTour();
                }
            }
        }

        @JavascriptInterface
        public boolean reveilActif() { return EcouteJarvis.enMarche(); }

        /** Rappel / minuteur : dit à voix haute + notification à l'heure (le service d'écoute garde le téléphone éveillé). */
        @JavascriptInterface
        public void rappel(long ms, String texte) {
            android.content.Context app = getApplicationContext();
            new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> {
                String t = "Rappel : " + texte;
                android.util.Log.i("JarvisReveil", "rappel : " + texte);
                MainActivity a = vivante();
                if (a != null) a.direVoix(t);
                try {
                    android.app.NotificationManager nm = app.getSystemService(android.app.NotificationManager.class);
                    if (android.os.Build.VERSION.SDK_INT >= 26) {
                        nm.createNotificationChannel(new android.app.NotificationChannel("jarvis_rappels", "Rappels de Jarvis",
                                android.app.NotificationManager.IMPORTANCE_HIGH));
                    }
                    android.app.Notification.Builder b = android.os.Build.VERSION.SDK_INT >= 26
                            ? new android.app.Notification.Builder(app, "jarvis_rappels") : new android.app.Notification.Builder(app);
                    nm.notify((int) (System.currentTimeMillis() % 100000), b.setSmallIcon(R.drawable.ic_jarvis)
                            .setContentTitle("Rappel de Jarvis").setContentText(texte).setAutoCancel(true).build());
                } catch (Exception ignored) { }
            }, Math.max(1000, ms));
        }

        /** « ouvre Waze », « ferme Snapchat »… : fait sur le téléphone ; "" = pas pour le téléphone. */
        @JavascriptInterface
        public String appsTel(String phrase) {
            try {
                String r = AppsTelephone.essayer(MainActivity.this, phrase);
                return r == null ? "" : r;
            } catch (Exception e) {
                return "";
            }
        }

        /** État de « Eh Jarvis » et dernière phrase entendue (petite ligne de la page). */
        @JavascriptInterface
        public String ecouteEtat() {
            if (!EcouteJarvis.active(MainActivity.this)) return "{}";
            if (!EcouteJarvis.enMarche()) {
                return "{\"actif\":true,\"etat\":\"arrêtée (rouvre l'appli ou vérifie le droit au micro)\",\"entendu\":\"\"}";
            }
            return EcouteJarvis.etatJson();
        }

        @JavascriptInterface
        public void stopSpeak() {
            if (ttsReady) { synchronized (MainActivity.this) { parolesEnCours = 0; } tts.stop(); }
        }

        /** 6.4 (23/12) : appel avec L'équipe : chaque IA a sa voix (ton et vitesse), lue à la suite. */
        @JavascriptInterface
        public void speakAvec(String text, float ton, float vitesse) {
            if (!ttsReady || text == null) return;
            synchronized (MainActivity.this) {
                parolesEnCours++;
                tts.setPitch(Math.max(0.5f, Math.min(2f, ton)));
                tts.setSpeechRate(Math.max(0.5f, Math.min(2f, vitesse)));
                if (tts.speak(text, TextToSpeech.QUEUE_ADD, null, "e" + System.nanoTime()) != TextToSpeech.SUCCESS) paroleFinie();
                tts.setPitch(1f);
                tts.setSpeechRate(1f);
            }
        }

        /** Vrai tant que le téléphone parle encore (l'appel attend la fin avant de réécouter). */
        @JavascriptInterface
        public boolean enTrainDeParler() {
            return ttsReady && (parolesEnCours > 0 || tts.isSpeaking());
        }

        /** Reconnaissance vocale du téléphone ; le texte revient dans window.__onSpeech. */
        @JavascriptInterface
        public void listen() {
            EcouteJarvis.microAppli(true);   // le bouton micro prend le micro : « Eh Jarvis » se met en pause
            runOnUiThread(() -> {
                if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 1);
                    speechResult(null, "autorise le micro puis réessaie");
                    return;
                }
                if (recognizer == null) {
                    recognizer = SpeechRecognizer.createSpeechRecognizer(MainActivity.this);
                    recognizer.setRecognitionListener(new RecognitionListener() {
                        public void onResults(Bundle b) {
                            ArrayList<String> r = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                            speechResult(r != null && !r.isEmpty() ? r.get(0) : null, "rien compris");
                        }
                        public void onError(int error) { speechResult(null, "code " + error); }
                        public void onReadyForSpeech(Bundle p) { }
                        public void onBeginningOfSpeech() { }
                        public void onRmsChanged(float v) { }
                        public void onBufferReceived(byte[] b) { }
                        public void onEndOfSpeech() { }
                        public void onPartialResults(Bundle b) { }
                        public void onEvent(int t, Bundle p) { }
                    });
                }
                Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
                i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
                i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "fr-FR");
                recognizer.startListening(i);
            });
        }

        @JavascriptInterface
        public void saveWol(String mac, String broadcast) {
            if (mac != null && !mac.isEmpty()) {
                prefs.edit().putString("mac", mac).putString("broadcast", broadcast).apply();
            }
        }

        /** Adresse Tailscale du PC donnée par Jarvis quand on est à la maison : retenue toute seule
         *  pour joindre le PC depuis la 4G/5G (plus besoin de la taper dans les réglages). */
        @JavascriptInterface
        public void saveTailscale(String ip) {
            if (ip != null && ip.matches("100\\.(6[4-9]|[7-9][0-9]|1[01][0-9]|12[0-7])\\.[0-9]{1,3}\\.[0-9]{1,3}")
                    && !ip.equals(prefs.getString("tailscale", ""))) {
                prefs.edit().putString("tailscale", ip).apply();
            }
        }

        @JavascriptInterface
        public String wake() {
            String mac = prefs.getString("mac", "");
            if (mac.isEmpty()) {
                return "Je ne connais pas encore l'adresse de ton PC. Ouvre l'appli une fois quand le PC est allumé.";
            }
            new Thread(() -> {
                try { sendMagicPacket(mac, prefs.getString("broadcast", "")); } catch (Exception ignored) { }
            }).start();
            return "Signal de rallumage envoyé. Le PC démarre, je me reconnecte dès qu'il répond.";
        }
    }

    /** Appelle une IA par son identifiant. Réponse : {"200", {"text": ...}} ou {code, erreur}. */
    /**
     * Discussion propre pour les IA (02/11 : « erreur Gemini » puis plus aucune IA) : une question restée sans
     * réponse laissait deux messages « user » d'affilée, que Gemini refuse ensuite à chaque fois. On fusionne les
     * messages qui se suivent du même côté, on commence par l'utilisateur et on finit par lui.
     */
    static JSONArray alterne(JSONArray msgs) throws Exception {
        JSONArray out = new JSONArray();
        String dernier = "";
        for (int i = 0; i < msgs.length(); i++) {
            JSONObject x = msgs.getJSONObject(i);
            String role = "assistant".equals(x.optString("role")) ? "assistant" : "user";
            String t = x.optString("content", "").trim();
            if (t.isEmpty()) continue;
            if (out.length() == 0 && "assistant".equals(role)) continue;
            if (role.equals(dernier)) {
                JSONObject p = out.getJSONObject(out.length() - 1);
                p.put("content", p.optString("content") + "\n" + t);
            } else {
                out.put(new JSONObject().put("role", role).put("content", t));
                dernier = role;
            }
        }
        while (out.length() > 0 && "assistant".equals(out.getJSONObject(out.length() - 1).optString("role"))) out.remove(out.length() - 1);
        return out;
    }

    private String[] appelIA(String ia, JSONArray msgs, String system, int maxTokens) throws Exception {
        msgs = alterne(msgs);
        if (msgs.length() == 0) return new String[]{"400", "question vide"};
        String k = cle(ia);
        switch (ia) {
            case "gemini": return callGemini(k, msgs, system, maxTokens);
            case "claude": return callClaude(k, msgs, system, maxTokens);
            case "grok": return callCompatible("https://api.x.ai/v1", k, msgs, system, maxTokens,
                    new String[]{"grok-4-latest", "grok-4", "grok-3-latest", "grok-3-mini"}, "grok");
            case "deepseek": return callCompatible("https://api.deepseek.com", k, msgs, system, maxTokens,
                    new String[]{"deepseek-chat"}, "deepseek");
            case "groq": return callCompatible("https://api.groq.com/openai/v1", k, msgs, system, maxTokens,
                    new String[]{"llama-3.3-70b-versatile", "openai/gpt-oss-120b"}, "");
            default: return new String[]{"0", "IA inconnue"};
        }
    }

    /** IA au format « OpenAI » (Grok, DeepSeek, Groq). Si aucun modèle connu n'existe plus,
     *  on demande la liste des modèles à l'IA et on prend le premier qui convient. */
    private String[] callCompatible(String base, String key, JSONArray msgs, String system, int maxTokens,
                                    String[] modeles, String filtre) throws Exception {
        JSONArray m = new JSONArray();
        if (system != null && !system.isEmpty()) m.put(new JSONObject().put("role", "system").put("content", system));
        for (int i = 0; i < msgs.length(); i++) {
            JSONObject x = msgs.getJSONObject(i);
            m.put(new JSONObject().put("role", "assistant".equals(x.optString("role")) ? "assistant" : "user")
                    .put("content", x.optString("content")));
        }
        JSONObject h = new JSONObject().put("content-type", "application/json").put("authorization", "Bearer " + key);
        ArrayList<String> essais = new ArrayList<>(java.util.Arrays.asList(modeles));
        String[] r = null;
        for (int i = 0; i < essais.size() && i < 6; i++) {
            JSONObject b = new JSONObject().put("model", essais.get(i)).put("messages", m)
                    .put("max_tokens", Math.max(maxTokens, 400)).put("temperature", 0.6);
            r = httpCall("POST", base + "/chat/completions", h, b.toString(), 60000);
            if ("200".equals(r[0])) {
                JSONObject msg = new JSONObject(r[1]).getJSONArray("choices").getJSONObject(0).getJSONObject("message");
                String txt = msg.optString("content", "").replaceAll("(?s)<think>.*?</think>", "").trim();
                return new String[]{"200", new JSONObject().put("text", txt).toString()};
            }
            // clé refusée, plus de crédit, trop de demandes : inutile d'essayer un autre modèle
            if ("401".equals(r[0]) || "402".equals(r[0]) || "403".equals(r[0])) break;
            if ("429".equals(r[0]) && i >= 1) break;   // trop de demandes : un 2e modèle au plus
            if (i == essais.size() - 1 && !filtre.isEmpty()) {
                String[] l = httpCall("GET", base + "/models", h, "", 15000);
                if ("200".equals(l[0])) {
                    JSONArray d = new JSONObject(l[1]).optJSONArray("data");
                    for (int j = 0; d != null && j < d.length(); j++) {
                        String id = d.getJSONObject(j).optString("id");
                        if (id.contains(filtre) && !id.contains("image") && !id.contains("vision")
                                && !id.contains("embed") && !essais.contains(id)) essais.add(id);
                    }
                }
            }
        }
        return r;
    }

    private static final String[] GEMINI_MODELES = {"gemini-flash-latest", "gemini-2.5-flash", "gemini-2.0-flash"};

    /** 12/11 (« Gemini : erreur 404 ») : les modèles connus n'existent plus. On demande à Google la liste de ses
     *  modèles et on ajoute ceux de la famille « flash » qui savent répondre (les plus récents d'abord). */
    private static void geminiAutresModeles(JSONObject h, ArrayList<String> modeles) {
        try {
            String[] l = httpCall("GET", "https://generativelanguage.googleapis.com/v1beta/models?pageSize=200", h, "", 15000);
            if (!"200".equals(l[0])) return;
            JSONArray d = new JSONObject(l[1]).optJSONArray("models");
            ArrayList<String> trouves = new ArrayList<>();
            for (int j = 0; d != null && j < d.length(); j++) {
                JSONObject m = d.getJSONObject(j);
                String id = m.optString("name").replace("models/", "");
                if (!String.valueOf(m.optJSONArray("supportedGenerationMethods")).contains("generateContent")) continue;
                if (!id.contains("flash") || id.contains("image") || id.contains("tts") || id.contains("live")
                        || id.contains("audio") || id.contains("embed") || modeles.contains(id)) continue;
                trouves.add(id);
            }
            java.util.Collections.sort(trouves, java.util.Collections.reverseOrder());   // gemini-3… avant gemini-2…
            ArrayList<String> stables = new ArrayList<>(), essais = new ArrayList<>();
            for (String id : trouves) (id.contains("preview") || id.contains("exp") ? essais : stables).add(id);
            modeles.addAll(stables);
            modeles.addAll(essais);
        } catch (Exception ignored) { }
    }

    private String[] callGemini(String key, JSONArray msgs, String system, int maxTokens) throws Exception {
        JSONArray contents = new JSONArray();
        for (int i = 0; i < msgs.length(); i++) {
            JSONObject m = msgs.getJSONObject(i);
            contents.put(new JSONObject()
                    .put("role", "assistant".equals(m.optString("role")) ? "model" : "user")
                    .put("parts", new JSONArray().put(new JSONObject().put("text", m.optString("content")))));
        }
        JSONObject b = new JSONObject().put("contents", contents)
                .put("generationConfig", new JSONObject().put("maxOutputTokens", Math.max(maxTokens, 800))
                        .put("temperature", 0.6));
        if (system != null && !system.isEmpty()) {
            b.put("systemInstruction", new JSONObject().put("parts",
                    new JSONArray().put(new JSONObject().put("text", system))));
        }
        JSONObject h = new JSONObject().put("content-type", "application/json").put("x-goog-api-key", key);
        String[] r = null;
        ArrayList<String> modeles = new ArrayList<>(java.util.Arrays.asList(GEMINI_MODELES));
        for (int n = 0; n < modeles.size() && n < 6; n++) {
            String model = modeles.get(n);
            r = httpCall("POST", "https://generativelanguage.googleapis.com/v1beta/models/" + model
                    + ":generateContent", h, b.toString(), 60000);
            if ("200".equals(r[0])) {
                JSONObject j = new JSONObject(r[1]);
                JSONArray parts = j.getJSONArray("candidates").getJSONObject(0)
                        .getJSONObject("content").getJSONArray("parts");
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < parts.length(); i++) {
                    if (!parts.getJSONObject(i).optBoolean("thought")) sb.append(parts.getJSONObject(i).optString("text"));
                }
                return new String[]{"200", new JSONObject().put("text", sb.toString().trim()).toString()};
            }
            // modèle absent, surchargé (503), trop de demandes sur ce modèle (429) : on essaie le suivant
            if (!"404".equals(r[0]) && !"503".equals(r[0]) && !"500".equals(r[0]) && !"429".equals(r[0])) break;
            if ("404".equals(r[0]) && n == modeles.size() - 1 && n < GEMINI_MODELES.length) geminiAutresModeles(h, modeles);
        }
        return r;
    }

    private String[] visionGemini(String key, String imageB64, String question, String system, int maxTokens)
            throws Exception {
        JSONArray parts = new JSONArray()
                .put(new JSONObject().put("inline_data", new JSONObject()
                        .put("mime_type", "image/jpeg").put("data", imageB64)))
                .put(new JSONObject().put("text", question));
        JSONObject b = new JSONObject()
                .put("contents", new JSONArray().put(new JSONObject().put("role", "user").put("parts", parts)))
                .put("generationConfig", new JSONObject().put("maxOutputTokens", Math.max(maxTokens, 800))
                        .put("temperature", 0.4));
        if (system != null && !system.isEmpty()) {
            b.put("systemInstruction", new JSONObject().put("parts",
                    new JSONArray().put(new JSONObject().put("text", system))));
        }
        JSONObject h = new JSONObject().put("content-type", "application/json").put("x-goog-api-key", key);
        String[] r = null;
        ArrayList<String> modeles = new ArrayList<>(java.util.Arrays.asList(GEMINI_MODELES));
        for (int n = 0; n < modeles.size() && n < 6; n++) {
            String model = modeles.get(n);
            r = httpCall("POST", "https://generativelanguage.googleapis.com/v1beta/models/" + model
                    + ":generateContent", h, b.toString(), 90000);
            if ("200".equals(r[0])) {
                JSONArray out = new JSONObject(r[1]).getJSONArray("candidates").getJSONObject(0)
                        .getJSONObject("content").getJSONArray("parts");
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < out.length(); i++) {
                    if (!out.getJSONObject(i).optBoolean("thought")) sb.append(out.getJSONObject(i).optString("text"));
                }
                return new String[]{"200", new JSONObject().put("text", sb.toString().trim()).toString()};
            }
            if (!"404".equals(r[0])) break;
            if (n == modeles.size() - 1 && n < GEMINI_MODELES.length) geminiAutresModeles(h, modeles);
        }
        return r;
    }

    /** Analyse d'image par Grok (format « OpenAI », image en data URL). */
    private String[] visionGrok(String key, String imageB64, String question, String system, int maxTokens)
            throws Exception {
        JSONArray m = new JSONArray();
        if (system != null && !system.isEmpty()) m.put(new JSONObject().put("role", "system").put("content", system));
        m.put(new JSONObject().put("role", "user").put("content", new JSONArray()
                .put(new JSONObject().put("type", "image_url").put("image_url", new JSONObject()
                        .put("url", "data:image/jpeg;base64," + imageB64).put("detail", "high")))
                .put(new JSONObject().put("type", "text").put("text", question))));
        JSONObject h = new JSONObject().put("content-type", "application/json").put("authorization", "Bearer " + key);
        ArrayList<String> essais = new ArrayList<>(java.util.Arrays.asList(
                "grok-4-latest", "grok-4", "grok-2-vision-latest"));
        String[] r = null;
        for (int i = 0; i < essais.size() && i < 7; i++) {
            JSONObject b = new JSONObject().put("model", essais.get(i)).put("messages", m)
                    .put("max_tokens", Math.max(maxTokens, 800)).put("temperature", 0.4);
            r = httpCall("POST", "https://api.x.ai/v1/chat/completions", h, b.toString(), 90000);
            if ("200".equals(r[0])) {
                String txt = new JSONObject(r[1]).getJSONArray("choices").getJSONObject(0)
                        .getJSONObject("message").optString("content", "").trim();
                return new String[]{"200", new JSONObject().put("text", txt).toString()};
            }
            if ("401".equals(r[0]) || "402".equals(r[0]) || "403".equals(r[0])) break;
            if ("429".equals(r[0]) && i >= 1) break;   // trop de demandes : un 2e modèle au plus
            // modèles connus introuvables : on demande à Grok la liste de ses modèles
            if (i == essais.size() - 1) {
                String[] l = httpCall("GET", "https://api.x.ai/v1/models", h, "", 15000);
                if ("200".equals(l[0])) {
                    JSONArray d = new JSONObject(l[1]).optJSONArray("data");
                    for (int j = 0; d != null && j < d.length(); j++) {
                        String id = d.getJSONObject(j).optString("id");
                        if (id.contains("grok") && !id.contains("image") && !id.contains("embed")
                                && !essais.contains(id)) essais.add(id);
                    }
                }
            }
        }
        return r;
    }

    private String[] visionClaude(String key, String imageB64, String question, String system, int maxTokens)
            throws Exception {
        JSONArray content = new JSONArray()
                .put(new JSONObject().put("type", "image").put("source", new JSONObject()
                        .put("type", "base64").put("media_type", "image/jpeg").put("data", imageB64)))
                .put(new JSONObject().put("type", "text").put("text", question));
        JSONArray msgs = new JSONArray().put(new JSONObject().put("role", "user").put("content", content));
        return callClaude(key, msgs, system, maxTokens);
    }

    private String[] callClaude(String key, JSONArray msgs, String system, int maxTokens) throws Exception {
        JSONObject h = new JSONObject().put("x-api-key", key).put("anthropic-version", "2023-06-01")
                .put("content-type", "application/json");
        String[] r = null;
        for (String model : new String[]{CLAUDE_MODEL, CLAUDE_FALLBACK}) {
            JSONObject b = new JSONObject().put("model", model).put("max_tokens", maxTokens).put("messages", msgs);
            if (system != null && !system.isEmpty()) b.put("system", system);
            r = httpCall("POST", "https://api.anthropic.com/v1/messages", h, b.toString(), 60000);
            if ("200".equals(r[0])) {
                JSONArray c = new JSONObject(r[1]).getJSONArray("content");
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < c.length(); i++) sb.append(c.getJSONObject(i).optString("text"));
                return new String[]{"200", new JSONObject().put("text", sb.toString().trim()).toString()};
            }
            if (!"404".equals(r[0]) && !"400".equals(r[0])) break;
        }
        return r;
    }

    private void speechResult(String text, String err) {
        EcouteJarvis.microAppli(false);
        String js = "window.__onSpeech(" + (text == null ? "null" : JSONObject.quote(text)) + ","
                + JSONObject.quote(err == null ? "" : err) + ")";
        runOnUiThread(() -> web.evaluateJavascript(js, null));
    }
}

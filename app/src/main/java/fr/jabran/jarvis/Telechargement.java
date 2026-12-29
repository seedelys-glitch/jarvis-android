package fr.jabran.jarvis;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/** 6.8 (29/12, demande de Jabran : que les IA puissent envoyer photos et documents dans L'équipe) : « ⬇ » sous une
 *  pièce jointe de L'équipe (photo, image créée par Gemini ou ChatGPT, document) la range dans Téléchargements/Jarvis.
 *  Seulement un fichier de la page L'équipe relayée par le Jarvis du PC, jamais un autre site. */
final class Telechargement {
    static final long TAILLE_MAX = 45L * 1024 * 1024;   // la page en garde 40 Mo au plus
    private static final Map<String, String> TYPES = new HashMap<>();
    static {
        String[][] t = {{"png", "image/png"}, {"jpg", "image/jpeg"}, {"jpeg", "image/jpeg"}, {"webp", "image/webp"},
                {"gif", "image/gif"}, {"heic", "image/heic"}, {"mp4", "video/mp4"}, {"m4v", "video/mp4"},
                {"mov", "video/quicktime"}, {"webm", "video/webm"}, {"3gp", "video/3gpp"},
                {"md", "text/markdown"}, {"txt", "text/plain"}, {"csv", "text/csv"}};
        for (String[] x : t) TYPES.put(x[0], x[1]);
    }

    private Telechargement() { }

    /** Vrai pour .../equipe/k/<jeton>/api/fichier?...&id=<12 hex>.<ext connue> en http(s). */
    static boolean accepte(String url) {
        try {
            URI u = new URI(url);
            String s = u.getScheme(), p = u.getRawPath();
            return ("http".equals(s) || "https".equals(s)) && p != null
                    && p.matches("/equipe/k/[A-Za-z0-9_-]{20,64}/api/fichier") && extension(url) != null;
        } catch (Exception e) {
            return false;
        }
    }

    static String parametre(String url, String cle) {
        try {
            String q = new URI(url).getRawQuery();
            if (q == null) return null;
            for (String morceau : q.split("&")) {
                int i = morceau.indexOf('=');
                if (i > 0 && morceau.substring(0, i).equals(cle)) {
                    return URLDecoder.decode(morceau.substring(i + 1), StandardCharsets.UTF_8.name());
                }
            }
        } catch (Exception ignored) { }
        return null;
    }

    /** L'extension vient du numéro du fichier rangé par la page (jamais du nom affiché, qu'on pourrait truquer). */
    static String extension(String url) {
        String id = parametre(url, "id");
        if (id == null || !id.matches("[0-9a-f]{12}\\.[a-z0-9]{2,4}")) return null;
        String ext = id.substring(id.indexOf('.') + 1);
        return TYPES.containsKey(ext) ? ext : null;
    }

    /** Nom du fichier enregistré : le nom affiché, sans chemin ni caractère bizarre, avec la vraie extension. */
    static String nom(String url) {
        String ext = extension(url), n = parametre(url, "nom");
        if (n == null) n = "";
        n = n.replace('\\', '/');
        n = n.substring(n.lastIndexOf('/') + 1);
        int point = n.lastIndexOf('.');
        if (point > 0) n = n.substring(0, point);
        n = n.replaceAll("[^\\p{L}\\p{N} ._-]", "").replaceAll("^[ .]+|[ .]+$", "");
        if (n.length() > 60) n = n.substring(0, 60).trim();
        if (n.isEmpty()) n = "jarvis-equipe";
        return n + "." + (ext == null ? "bin" : ext);
    }

    static String type(String nom) {
        String ext = nom.substring(nom.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
        String t = TYPES.get(ext);
        return t == null ? "application/octet-stream" : t;
    }
}

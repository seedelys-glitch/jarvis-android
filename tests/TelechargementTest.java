import fr.jabran.jarvis.TelechargementAcces;

/** Lancer : javac -d /tmp/t app/src/main/java/fr/jabran/jarvis/Telechargement.java tests/TelechargementAcces.java tests/TelechargementTest.java && java -cp /tmp/t TelechargementTest */
public class TelechargementTest {
    static int ok = 0, ko = 0;
    static void vrai(boolean b, String what) { if (b) ok++; else { ko++; System.out.println("RATE " + what); } }

    public static void main(String[] a) {
        String base = "http://pc.exemple:8765/equipe/k/AbCdEfGhIjKlMnOpQrStUv/api/fichier?onglet=general&id=";
        String img = base + "0123456789ab.png&telecharger=1&nom=col_roule_bleu_nuit.jpg";
        vrai(TelechargementAcces.accepte(img), "image de L'équipe acceptée");
        vrai(TelechargementAcces.nom(img).equals("col_roule_bleu_nuit.png"), "vraie extension : " + TelechargementAcces.nom(img));
        vrai(TelechargementAcces.type("a.png").equals("image/png") && TelechargementAcces.type("plan.md").equals("text/markdown"), "types");
        String doc = base + "0123456789ab.md&telecharger=1&nom=" + "plan%20site%20VTC.md";
        vrai(TelechargementAcces.nom(doc).equals("plan site VTC.md"), "nom avec espaces : " + TelechargementAcces.nom(doc));
        String piege = base + "0123456789ab.png&nom=..%2F..%2FAndroid%2Fdata%2Fvirus.apk";
        vrai(TelechargementAcces.nom(piege).equals("virus.png"), "pas de chemin : " + TelechargementAcces.nom(piege));
        vrai(TelechargementAcces.nom(base + "0123456789ab.csv").equals("jarvis-equipe.csv"), "sans nom");
        vrai(!TelechargementAcces.accepte("https://site-pirate.com/api/fichier?id=0123456789ab.png"), "autre site refusé");
        vrai(!TelechargementAcces.accepte(base + "0123456789ab.apk"), "type inconnu refusé");
        vrai(!TelechargementAcces.accepte(base + "../../reglages.txt"), "chemin détourné refusé");
        vrai(!TelechargementAcces.accepte("file:///equipe/k/AbCdEfGhIjKlMnOpQrStUv/api/fichier?id=0123456789ab.png"), "file: refusé");
        vrai(!TelechargementAcces.accepte("http://pc.exemple:8765/equipe/k/court/api/fichier?id=0123456789ab.png"), "jeton trop court");
        System.out.println("Téléchargement : " + ok + " OK, " + ko + " raté(s)");
        if (ko > 0) System.exit(1);
    }
}

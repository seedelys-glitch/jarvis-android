package fr.jabran.jarvis;

/** Pour les tests : Telechargement n'est visible que dans son paquet. */
public final class TelechargementAcces {
    private TelechargementAcces() { }
    public static boolean accepte(String url) { return Telechargement.accepte(url); }
    public static String nom(String url) { return Telechargement.nom(url); }
    public static String type(String nom) { return Telechargement.type(nom); }
}

"""Essai tactile hors ligne avec Playwright et Chrome, sans appel au vrai PC."""
from pathlib import Path

from playwright.sync_api import sync_playwright


PAGE = Path(__file__).resolve().parents[1] / "app/src/main/assets/mobile.html"
COMMANDES = [
    "mode trading", "mode vibe code", "range les écrans", "fin du mode vibe code",
    "mode cinéma", "grand cinéma", "mode normal", "mode concentration", "fin de la concentration",
]

with sync_playwright() as p:
    navigateur = p.chromium.launch(channel="chrome", headless=True)
    for largeur, hauteur in [(320, 620), (360, 780), (412, 915)]:
        page = navigateur.new_page(viewport={"width": largeur, "height": hauteur},
                                   is_mobile=True, has_touch=True, reduced_motion="reduce")
        page.set_default_timeout(4000)
        page.route("**/*", lambda r: r.continue_() if r.request.url.startswith("file:") else r.abort())
        page.add_init_script("""
        window.appels = [];
        window.connecte = true;
        window.statut = 200;
        window.JarvisAndroid = {
          findPc: () => connecte ? 'https://pc.invalid' : '', code: () => '', hasClaude: () => false,
          echelleTexte: () => innerWidth <= 320 ? 1.3 : 1,
          http(id, methode, url, entetes, corps) {
            if (url.endsWith('/api/cmd')) {
              appels.push(JSON.parse(corps).text);
              setTimeout(() => __native(id, statut, '{"done":true,"replies":["Reçu"]}'), 100);
            } else if (url.endsWith('/api/status')) __native(id, 200, '{}');
            else __native(id, 503, '{}');
          }
        };
        """)
        page.goto(PAGE.as_uri())
        page.locator("#modesTab").tap()
        page.locator("#modesModal.open").wait_for()
        boutons = page.locator("[data-mode]")
        assert boutons.count() == len(COMMANDES)
        assert boutons.evaluate_all("bs => bs.every(b => b.offsetHeight >= 44 && b.scrollWidth <= b.clientWidth)")
        for i in range(len(COMMANDES)):
            boutons.nth(i).tap()
            page.wait_for_function('document.querySelector("#modeRetour").innerText === "Reçu"')
        assert page.evaluate("appels") == COMMANDES
        for statut, attendu in [(401, "code"), (429, "bloqué"), (500, "Pas de réponse")]:
            page.evaluate("s => window.statut = s", statut)
            boutons.first.tap()
            page.wait_for_function('m => document.querySelector("#modeRetour").innerText.includes(m)', arg=attendu)
        page.evaluate("connecte = false; PC = null")
        boutons.first.tap()
        page.wait_for_function('document.querySelector("#modeRetour").innerText.includes("injoignable")')
        assert len(page.evaluate("appels")) == len(COMMANDES) + 3
        assert page.evaluate("window.__retour()")
        page.close()
        print(largeur, "px OK")
    navigateur.close()

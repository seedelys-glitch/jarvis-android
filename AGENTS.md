# Règles pour ChatGPT / Codex et Claude — Jarvis pour Android

Jabran est trader prop firm sur le Micro Gold (MGC), en France, et parle en français informel. Ce dépôt (PUBLIC) est
l'appli Android de son assistant Jarvis : elle se connecte au Jarvis du PC (dépôt privé `seedelys-glitch/jarvis-pc`)
pour le réveil, les commandes, la discussion et le journal de trading, et peut rallumer le PC à distance (Wake-on-LAN).
Téléphone de Jabran : Samsung S24. L'APK se télécharge dans l'onglet Releases.
- Dépôt public : jamais de clé, d'adresse privée, de code d'appli ni de donnée de trading dans le code ou les commits.
- `app/src/main/assets/bureau.js` et `desk.js` sont des copies des fichiers `ui/` de `jarvis-pc` : les changer là-bas
  d'abord, puis recopier ici.

## Règles obligatoires (pour Claude, ChatGPT / Codex et tout autre agent)
- Réponses à Jabran : en français simple, 2-3 lignes de résultat, **jamais de code ni de commande**. **Une seule
  action à la fois**, une question à la fois avec des choix : Jabran est vite submergé quand il y a trop de choses
  ouvertes.
- Clés et secrets (`.env`, `reglages.txt`, `gmail.txt`, `telegram.txt`, `*.pem`, `*.keystore`, `*.jks`, fichiers de
  clés) : on n'y touche jamais (ni lire, ni afficher, ni copier, ni modifier) et on ne demande jamais de clé.
- Honnêteté : ne prétends jamais avoir lancé, testé ou vérifié ce que tu n'as pas fait. Jamais de chiffre inventé :
  « ? » quand une info manque.
- Trading : recherche, analyse et simulation seulement. Rien ne passe, ne modifie ni n'annule un ordre.
- Git : commits en français, « avant : … » puis « fait : … ». Ne pousse jamais sur `main`.

## Travail à deux : Claude et ChatGPT (décidé par Jabran le 14/12/2026, sur tous ses projets depuis le 16/12)
Deux cerveaux différents = un contre-pouvoir, pas deux ouvriers qui font la même chose.
| Qui | Rôle |
| --- | --- |
| **Claude** (Claude Code) | Construit. Ses branches : `claude/...` |
| **ChatGPT / Codex** | Relit chaque PR de Claude (revue de code automatique), fait la recherche, joue l'avocat du diable. Petites tâches seulement si Jabran les lui donne. Ses branches : `codex/...` |
| **Jabran** | Seul à fusionner dans `main`. |

- Ne modifie pas une branche `claude/...` : fais une remarque ou une PR à part.
- Revue de code : cherche d'abord ce qui casse (bug, règle ci-dessus non respectée, clé qui fuit, ordre de bourse
  possible), puis seulement le style. Dis clairement « rien de bloquant » quand c'est le cas.
- Projet de référence (feuille de route de Jabran, mode d'emploi du travail à deux) : le dépôt
  `seedelys-glitch/tradingagents-pc` (`PROJECT_STATUS.md`, `AGENTS.md`, `docs/TRAVAIL-AVEC-CHATGPT.md`).

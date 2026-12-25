<div align="center">

<img src="assets/logo.png" alt="SkyHand" width="140">

# SHAuctions

*Hôtel des ventes (/hdv) : ventes directes et enchères, invendus, historique et annulation par le staff.*

<img src="https://img.shields.io/badge/Paper-26.4-f2a900?style=for-the-badge" alt="Paper 26.4"> <img src="https://img.shields.io/badge/Java-25-e76f00?style=for-the-badge" alt="Java 25"> <img src="https://img.shields.io/badge/SkyHand-Opale-3aa655?style=for-the-badge" alt="SkyHand Opale">

</div>

---

## Présentation

Hôtel des ventes (/hdv) : ventes directes et enchères, invendus, historique et annulation par le staff.

- **Saisie par dialogue natif** : sur un client 1.21.6 ou plus, miser sur une enchère (clic gauche dans la page Enchères) ou donner la raison d'une annulation staff (clic droit) ouvre un dialogue avec un champ de saisie et deux boutons, **Miser / Valider** et **Annuler**, à la place de « saisissez dans le chat, tapez annuler ». Échap annule proprement. Le dialogue rappelle l'objet, la meilleure offre, la mise minimum et le temps restant.
- **Mêmes règles que le chat** : le montant est lu comme au chat (virgule décimale, espaces ignorés, strictement positif) puis transmis à la même méthode de mise, qui revérifie tout côté serveur : enchère encore ouverte, vendeur, meilleur enchérisseur, minimum, incrément, solde, concurrence. Les messages d'erreur sont ceux du chat. Aucun plafond n'est imposé aux gros montants (champ texte, pas de curseur).
- **Saisie à usage unique** : chaque dialogue porte un jeton aléatoire ; un clic n'est pris en compte que si le jeton, le type de saisie et le joueur correspondent, avant expiration (`dialogues.expiration-secondes`). La saisie est annulée si le joueur se déconnecte ou si l'enchère disparaît (annulée, expirée, remportée).
- **Titre en première ligne, joueur aveuglé** : le titre d'un dialogue (mise, raison d'annulation, nouvelle recherche) est la première ligne du corps, l'icône d'avertissement du client reste seule sur la barre de titre. Le joueur est aveuglé tant que le dialogue est affiché, pour lire le texte sur fond noir ; l'effet est retiré dès qu'il clique un bouton du dialogue, sinon dès qu'il tourne la caméra, se déplace ou ouvre un inventaire, et un joueur déjà aveugle n'est pas touché. Se coupe avec `dialogues.aveugler-pendant-dialogues: false`.
- **Repli sur le chat** : les clients plus anciens (ViaVersion donne leur version), `dialogues.actif: false` ou une API de dialogues absente gardent la saisie par chat.
- **Saisie au chat** : une mise refusée (trop basse, solde insuffisant, course perdue) ne ferme pas l'attente : le message d'erreur habituel s'affiche, puis le plugin redemande un montant (`bid_retry_prompt`), si bien que le montant retapé ne part pas dans le chat public. L'attente ne se termine que sur une mise acceptée, `annuler`, l'expiration (60 s depuis la dernière tentative) ou une enchère devenue indisponible. `NaN`, `Infinity`, `0` et les négatifs sont refusés comme un montant invalide. La saisie est prise avant les autres plugins de chat (mute, chat d'île, régions, SHChatControl) : le montant tapé n'est jamais diffusé ni avalé par eux.

Les mises en vente, achats, mises, enchères remportées, retraits et annulations du staff sont écrits dans les fichiers `mises-en-vente`, `achats`, `encheres`, `retraits` et `staff` de SHLogs (`plugins/SHLogs/SHAuctions/`) ; les enchères et ventes du serveur dans `encheres-serveur` et `ventes-serveur`, les annonces débloquées et l'argent qui a dû attendre dans `staff`.

Utilisé sur : **Opale**.

## Prix, recherche et enchères suivies

- **Fenêtre de mise en vente** : `/hdv sell` sans prix, ou le bouton « Vendre l'objet en main » de `/hdv`, ouvre un dialogue qui montre l'annonce la moins chère du même objet chez les autres vendeurs (à l'unité, et ce que ferait la pile en main à ce prix) et ses trois dernières ventes avec leur âge, puis demande le prix de la pile et la durée. Rien n'est retiré avant la validation : l'objet en main est comparé une seconde fois à celui de la fenêtre, puis la mise en vente passe par la même méthode que `/hdv sell <prix> [durée]`, qui ne change pas. Un prix refusé rouvre la fenêtre avec la raison et la saisie. Client sans dialogue : les prix s'écrivent dans le chat, avec la commande à taper. « Le même objet » se règle dans `objets.yml` (mêmes règles que les shops joueurs : clé, spawner, fiole, livre maison… ; sinon matière, enchantements, description et données de plugin, sans l'usure ni le nom d'enclume). Section `fenetre-vente`.
- **Tri par prix** : un bouton de `/hdv` (action `TOGGLE_SORT`) passe des ventes les plus récentes aux moins chères, comparées à l'unité. Le choix du joueur tient jusqu'à sa déconnexion.
- **Recherche dans l'historique** : bouton du menu Historique (action `SEARCH_HISTORY`) ou `/hdv history [global] <texte>`. Même moteur et même fichier de synonymes que les coffres et les shops joueurs (`recherche.yml`) : accents, majuscules, fautes de frappe, pluriels, mots dans le désordre, débuts de mot ; nom donné par un joueur, enchantements (ceux d'un livre compris), potion, créature d'un spawner, description, pseudo du vendeur et de l'acheteur. La recherche personnelle couvre ses ventes et ses achats, la recherche globale (`shauctions.history.global`) tout le serveur. Les ventes passées sont résumées en mémoire au démarrage (sans leurs objets), hors du fil principal, puis complétées à chaque usage par les seules ventes nouvelles.
- **Enchères suivies** : un clic droit dans la page Enchères (Maj + clic droit pour le staff, dont le clic droit annule) suit une enchère sans miser. Deux minutes avant la fin, le joueur reçoit un message cliquable qui ouvre la mise ; hors ligne à ce moment-là, il le reçoit s'il se connecte avant la fin. Dix suivis au plus, gardés en base d'un redémarrage à l'autre et oubliés avec l'enchère. Section `encheres-suivies`.

Une enchère où le joueur a déjà la meilleure offre se voile de blanc : miser est refusé tant que personne ne surenchérit. `{encherir}` et `{en_tete}` de `menus/auction_bids.yml` montrent la ligne qui va avec.

## Enchères et ventes du serveur

Chaque jour, le serveur met lui-même des lots aux enchères (page Enchères, section `encheres-serveur`) et en vente à prix fixe (page Ventes, section `ventes-serveur`) ; `actif: true` active chaque type. But : donner aux SHC une dépense désirable qui les retire de l'économie. Aucune limite par joueur : seul l'étalement aléatoire des heures laisse sa chance à tout le monde.

- **Annonces comme celles d'un joueur** : vendeur affiché `vendeur` (SkyHand). Enchères : mises au dialogue ou au chat, remboursement du surenchéri, anti-snipe, écart minimal entre deux mises propre à chaque lot (`increment-min`). Ventes : un seul exemplaire au prix fixe `prix`, achat par la page Ventes comme toute vente directe ; la vente disparaît une fois achetée ou à la fin de sa durée.
- **Argent retiré du jeu** : l'offre gagnante ou le prix payé n'est versé à personne.
- **Lot remis par commandes** : les `commandes` du lot sont lancées par la console pour le joueur (`%player%`). Joueur connecté avec une place libre : tout de suite. Hors ligne (enchère), inventaire plein ou serveur en train de s'arrêter : le lot part dans ses invendus (signalés à la connexion, `/hdv expired`) et les commandes sont lancées quand il le récupère. L'objet affiché dans l'HDV n'est jamais donné. L'objet porte son lot (id, type, commandes, incrément) : un reload qui change les lots ne touche pas une annonce en cours.
- **Sans offre / sans acheteur** : l'annonce disparaît, rien ne bouge.
- **Planning** : chaque lundi 00:00 (heure du serveur), chaque jour de la semaine reçoit entre `par-jour.min` et `par-jour.max` enchères et autant de ventes, à des heures tirées dans la `plage-horaire` (une par tranche égale de la plage), avec `ecart-minimal-minutes` entre deux débuts ; les ventes gardent aussi leur écart avec les enchères. Durées tirées dans `duree-minutes`. Le jour de la mise en route reçoit sa part au prorata. Le planning est gardé dans `plugins/SHAuctions/encheres-serveur.yml` : les redémarrages ne le changent pas ; une annonce dont l'heure passe serveur éteint est lancée au démarrage si sa plage n'est pas finie, sinon notée manquée. Changer les réglages refait la suite de la semaine. Si l'écart minimal ne laisse pas la place d'en mettre autant dans un jour, ce jour en reçoit moins.
- **Tirage des lots** : au prorata de `poids` (0 = jamais tiré, lançable à la main). Un lot lancé (enchère ou vente) depuis moins de `repetition-minimale-heures` (24 par défaut) n'est pas retiré, sauf s'il ne reste aucun autre lot tirable. La config fournie ne porte que quelques lots d'exemple.
- **Annonces** : chaque nouvelle enchère (`server_auction_start`, cliquable : ouvre `/hdv encheres`) et chaque nouvelle vente (`server_sale_start`, cliquable : ouvre `/hdv`) sont annoncées à tout le serveur, objet survolable, son `son-annonce` si réglé ; le gagnant d'une enchère aussi (`server_auction_result`).

## Stockage et échanges

- **Base MariaDB** (`base-de-donnees`) : tables `shauctions_auctions`, `shauctions_sold_items`, `shauctions_expired_items`, `shauctions_wanted`, `shauctions_bids` (journal des mises), `shauctions_owed` (argent dû aux joueurs) et `shauctions_follows` (enchères suivies), créées au premier démarrage. Base injoignable au démarrage : l'HDV reste fermé.
- **Rien en base depuis le fil principal** : les annonces en cours sont gardées en mémoire, objets déjà lus (menus, dialogues, limites) ; l'historique, les invendus et les recherches sont lus juste avant d'ouvrir leur menu. Un achat, une mise, une annulation, une mise en vente, une récupération ou un règlement se déroule hors du fil principal ; seules ses étapes de jeu (argent, inventaire, messages, menus) repassent sur le fil principal. À l'arrêt, les opérations en cours vont au bout avant la fermeture de la base.
- **Objets** : enregistrés au format de Paper (`ItemStack#serializeAsBytes`, mis à jour par le jeu d'une version à l'autre). Un objet encore à l'ancien format (flux d'objets Java de Bukkit) reste lisible. Une mise en vente d'une pile de plus de 99 objets est refusée avec sa raison.
- **Achat** : l'annonce est réservée en base avant tout mouvement d'argent (`UPDATE ... WHERE claim_token IS NULL`) ; un seul acheteur l'obtient, même si deux confirment au même instant. Puis l'acheteur paie, et l'annonce est supprimée avec l'écriture de la vente et du prix dû au vendeur dans une seule transaction. Un échec en route rend l'argent et libère la réservation ; un acheteur parti avant la livraison retrouve l'objet dans ses invendus.
- **Mise** : l'argent est mis de côté, puis une transaction verrouille l'enchère (`SELECT ... FOR UPDATE`), revérifie toutes les règles (échéance, vendeur, meilleur enchérisseur, minimum, anti-snipe) et rend l'enchérisseur qu'elle remplace : c'est lui qui est remboursé, une fois. Chaque mise prise laisse une ligne dans `shauctions_bids`.
- **Argent dû** : le prix d'une vente ou d'une enchère gagnée, une mise dépassée ou annulée est écrit dans la même transaction que ce qui le fait naître, puis versé et effacé aussitôt. Quand l'économie refuse (joueur qu'elle ne connaît pas, argent au maximum, Essentials en panne), il attend en base et repart tout seul : au démarrage, à la connexion du joueur, à chaque passage de la tâche des échéances, ou par `/shauctions release`. Un versement est réservé avant d'être fait : il n'est fait qu'une fois. Coupé par un arrêt, il est jugé au démarrage d'après l'argent du joueur.
- **Annulation et échéance** : transaction qui verrouille, supprime et range l'objet ; le remboursement et le paiement du vendeur se calculent sur la ligne verrouillée. La fin des annonces est surveillée chaque seconde, en mémoire, et réglée dès qu'elle tombe ; un passage complet (purge des vieux invendus et relecture des annonces en mémoire comprises) a lieu au moins toutes les `tasks.expiration_check_interval_seconds`.
- **Mise en vente** : l'annonce est écrite réservée (invisible) et ne devient visible qu'une fois l'objet retiré de l'inventaire ; un vendeur parti entre-temps garde son objet.
- **Opération interrompue** (serveur arrêté brutalement au milieu) : une mise en vente jamais publiée est supprimée peu après le démarrage (l'inventaire du vendeur est revenu à sa dernière sauvegarde, l'objet y est). Un achat est rejugé au démarrage, avant que quelqu'un ne joue : la réservation garde l'acheteur et l'argent qu'il avait. Rien n'a bougé : l'annonce revient en vente. Débité : la vente est enregistrée, l'objet l'attend dans ses invendus et le vendeur est payé. Des comptes qui ne tombent pas juste ne décident rien : la console le signale et l'annonce attend `/shauctions release`. L'inventaire du vendeur, de l'acheteur ou du gagnant est écrit dès qu'un objet en sort ou y entre : il s'accorde toujours avec la base.
- **Base lente ou coupée** : une écriture qui bouge un objet ou de l'argent attend sa réponse aussi longtemps qu'il le faut, sans gêner le serveur (`base-de-donnees.delai-ms` ne limite que la connexion et les lectures). Si la connexion se coupe au milieu, le plugin attend son retour et lui demande ce qu'elle a fait avant de rendre un objet, un montant ou une annonce : rien n'est doublé, perdu ni bloqué. À l'arrêt du serveur, elle n'est attendue que dix secondes : un objet rendu ou livré sans sa réponse est noté sur le joueur, dans la même sauvegarde, et la base est mise d'accord au démarrage suivant.

## Ventes pendant l'absence

À sa connexion, un vendeur apprend ce qui s'est vendu pendant son absence (`offline_sales`) : un message dans le chat, ou rien avec `absence.message: false`. La même information se lit dans `%shauctions_absence%` (PlaceholderAPI), en une ligne courte et colorée sans préfixe, vide s'il n'y a rien (textes `offline_sale_line` et `offline_sales_line` de `messages.yml`). Elle est lue en base hors du fil principal à la connexion et gardée jusqu'au départ. Les ventes ne sont notées comme annoncées qu'une fois montrées (message écrit ou placeholder lu) : un vendeur reparti avant de les voir les retrouve à sa connexion suivante.

## Dépendances

- Optionnelles : `Vault` et `Essentials` (l'économie), `ViaVersion` (version du client pour choisir dialogue ou chat ; sans lui tous les clients sont considérés compatibles), `SHLogs` (journal des actions, sinon écrit dans la console), `PlaceholderAPI` (`%shauctions_absence%`)
- Base MariaDB (section `base-de-donnees`)
- Bibliothèques chargées par Paper (`libraries:`) : HikariCP et le pilote MariaDB

## Commandes

| Commande | Alias | Description | Permission |
|---|---|---|---|
| `/hdv` | `/ah`, `/auctionhouse` | Ouvre l'hôtel des ventes. Sous-commandes joueur : `sell` (sans prix : fenêtre de mise en vente), `bid`, `encheres` (page Enchères), `history [global] [texte cherché]`, `expired`, `ownsales`, `recherche`. | `shauctions.use` |
| `/shauctions reload` | — | Recharge `config.yml`, `messages.yml`, `recherche.yml`, `objets.yml` et les menus. Un fichier illisible ne change rien : le message donne le fichier et l'erreur. Replanifie la tâche des échéances. La section `base-de-donnees` et `economy.use_vault` demandent un redémarrage ; les données ne sont jamais touchées. | `shauctions.admin.reload` |
| `/shauctions info <joueur>` | — | Ventes, enchères, invendus et ventes terminées d'un joueur, avec ses limites s'il est connecté. | `shauctions.admin.info` |
| `/shauctions plan` | — | Planning de la semaine des enchères et ventes du serveur : date, type, durée, état (prévue, lancée et lot, retirée, manquée). | `shauctions.admin.plan` |
| `/shauctions launch [vente] <lot\|random> [durée]` | — | Lance tout de suite une enchère du serveur (une vente avec `vente`) sur ce lot, hors planning (durée : `2m`, `1h30m`, `3` = 3 h ; sans durée, tirée dans `duree-minutes` de la section). | `shauctions.admin.launch` |
| `/shauctions skip [enchere\|vente]` | — | Retire du planning la prochaine enchère ou vente du serveur prévue (la prochaine des deux sans précision). | `shauctions.admin.skip` |
| `/shauctions blocked` | — | Annonces bloquées, avec leur numéro et la raison (le serveur s'est coupé au milieu d'une vente ou d'un achat, elles ne se voient plus dans `/hdv`), et argent que l'économie n'a pas encore pu verser à un joueur. | `shauctions.admin.blocked` |
| `/shauctions release <numéro> [relist\|sold\|pay\|clear]` | — | Demande à la base ce qui est arrivé à une annonce, la débloque si c'est sûr et verse l'argent qui attend. Dans le doute rien n'est fait : la réponse donne l'argent du joueur juste avant et les suites possibles, `relist` (remise en vente) ou `sold` (vente conclue : objet dans les invendus de l'acheteur, vendeur payé) pour un achat coupé, `pay` (argent versé) ou `clear` (déjà reçu) pour un versement coupé. `clear` efface aussi un argent qui attend et qu'on a déjà donné à la main. | `shauctions.admin.release` |

`/shauctions` marche aussi depuis la console. `/hdv reload` est aussi accepté et fait la même chose que `/shauctions reload`. Sans argument, `/shauctions` rappelle les sous-commandes que l'on a le droit d'utiliser.

## Permissions

| Permission | Description | Par défaut |
|---|---|---|
| `shauctions.use` | Permet d'utiliser les fonctionnalités de base de l'HDV (ouvrir, voir). | `true` |
| `shauctions.sell` | Permet de mettre des items en vente. | `true` |
| `shauctions.buy` | Permet d'acheter des items. | `true` |
| `shauctions.bid` | Permet de mettre des items aux enchères et de miser. | `true` |
| `shauctions.menu.bids` | Permet d'ouvrir la page des Enchères. | `true` |
| `shauctions.menu.ownsales` | Affiche le bouton "Vos objets en vente" dans les menus. | `true` |
| `shauctions.menu.expired` | Affiche le bouton "Vos invendus" dans les menus. | `true` |
| `shauctions.menu.history` | Affiche le bouton "Historique des ventes" dans les menus. | `true` |
| `shauctions.history.self` | Permet de voir son propre historique de ventes et d'y chercher ses ventes et ses achats. | `true` |
| `shauctions.history.global` | Permet de voir l'historique global des ventes et d'y chercher. | `op` |
| `shauctions.expired.claim` | Permet de réclamer ses items expirés. | `true` |
| `shauctions.cancel.self` | Permet d'annuler ses propres ventes. | `true` |
| `shauctions.cancel.others` | Permet d'annuler les ventes des autres joueurs (admin). | `op` |
| `shauctions.ownsales.view` | Permet d'utiliser la commande `/hdv ownsales` (le bouton des menus passe par `shauctions.menu.ownsales`). | `op` |
| `shauctions.recherches.use` | Onglet Recherches de l'HDV. | `true` |
| `shauctions.recherches.admin` | Supprimer n'importe quelle recherche, sans délai entre deux publications. | `op` |
| `shauctions.admin` | Toute l'administration (parent des permissions suivantes). | `op` |
| `shauctions.admin.reload` | `/shauctions reload` et `/hdv reload`. | `op` |
| `shauctions.admin.info` | `/shauctions info`. | `op` |
| `shauctions.admin.plan` | `/shauctions plan`. | `op` |
| `shauctions.admin.launch` | `/shauctions launch`. | `op` |
| `shauctions.admin.skip` | `/shauctions skip`. | `op` |
| `shauctions.admin.blocked` | `/shauctions blocked`. | `op` |
| `shauctions.admin.release` | `/shauctions release`. | `op` |

Paliers (nœuds construits à partir d'un nombre, non déclarés) :

| Permission | Effet |
|---|---|
| `shauctions.limit.<n>` (ou `unlimited`, `*`) | Ventes simultanées, exemple `shauctions.limit.4`. La plus grande valeur l'emporte. |
| `shauctions.bidlimit.<n>` (ou `unlimited`, `*`) | Enchères simultanées, exemple `shauctions.bidlimit.1`. |
| `shauctions.recherches.max.<n>` | Recherches en cours, exemple `shauctions.recherches.max.6`. |

## Configuration

Fichiers par défaut, avec des valeurs d'exemple. Cliquez sur un fichier pour l'ouvrir :

<pre>
plugins/SHAuctions/
├── <a href="src/main/resources/config.yml">config.yml</a>        sections encheres-serveur et ventes-serveur (planning, lots), fenetre-vente, encheres-suivies, recherche-historique, dialogues.actif, dialogues.min-protocol (771 = 1.21.6), dialogues.expiration-secondes, dialogues.aveugler-pendant-dialogues, section logs (fichier et format de chaque ligne SHLogs)
├── <a href="src/main/resources/recherche.yml">recherche.yml</a>     recherche dans l'historique : fautes acceptées, mots ignorés, synonymes des joueurs
├── <a href="src/main/resources/objets.yml">objets.yml</a>        quand deux objets sont le même pour comparer leurs prix
├── assets/           noms français et anglais du jeu, refaits par le plugin quand le serveur change de version
├── encheres-serveur.yml  planning de la semaine des enchères et ventes du serveur (écrit par le plugin)
├── <a href="src/main/resources/messages.yml">messages.yml</a>      messages server_* (enchères et ventes du serveur), section dialogues (titres, champs, boutons, erreurs), messages dialog_* et bid_retry_prompt ; les clés manquantes (dont generic_error_occurred) sont ajoutées au fichier du serveur au premier démarrage
└── menus/
    ├── <a href="src/main/resources/menus/auction_bids.yml">auction_bids.yml</a>
    ├── <a href="src/main/resources/menus/confirm_purchase.yml">confirm_purchase.yml</a>
    ├── <a href="src/main/resources/menus/expired_items.yml">expired_items.yml</a>
    ├── <a href="src/main/resources/menus/main_auction_house.yml">main_auction_house.yml</a>
    ├── <a href="src/main/resources/menus/own_sales.yml">own_sales.yml</a>
    ├── <a href="src/main/resources/menus/own_wanted_requests.yml">own_wanted_requests.yml</a>
    ├── <a href="src/main/resources/menus/sales_history.yml">sales_history.yml</a>
    └── <a href="src/main/resources/menus/wanted_requests.yml">wanted_requests.yml</a>
</pre>

## Compilation

Java 25 et Maven :

```bash
mvn clean package
```

Le pom parent et les classes communes viennent de [SHSocle](https://github.com/CryLegende/SHSocle) : `mvn install` dans son dossier avant la première compilation.

Le jar est généré dans `target/`. Les tests tournent sans serveur : planning du serveur (1 à 3 enchères et ventes par jour, plage horaire, écarts, planning relu après redémarrage), durées et prix affichés, cache des annonces et tri par prix, recherche dans l'historique, objets comparés (vrais objets du serveur), enchères suivies, et les règles « une seule fois » avec de vraies courses entre fils (une seule réservation, chaque mise remplacée remboursée une fois, échéance réglée une fois, invendu récupéré une fois, annonce débloquée une fois, argent dû versé une fois). Ces derniers tournent sur H2 en mode MariaDB, ou sur une vraie base MariaDB jetable avec `SHAU_TEST_URL`, `SHAU_TEST_USER`, `SHAU_TEST_PASSWORD`.

---

<div align="center">

<sub>Développé par <b>Cry_Legende</b> pour le serveur <b>SkyHand</b> · Tous droits réservés</sub>

</div>

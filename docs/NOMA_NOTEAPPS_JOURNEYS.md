# Noma : écrire, retrouver, garder

Sources consultées le 7 décembre 2026. Le lien partagé est celui du
[subreddit r/noteapps](https://www.reddit.com/r/noteapps/), pas un message
individuel. Aucun mégafil épinglé n’a été identifié dans les vues Best et Hot
consultées. Les parcours ci-dessous sont **reconstruits à partir des usages
décrits**, pas présentés comme des parcours officiels ni une étude quantitative.

## Références et décisions

| Référence | Ce qu’elle montre | Ce que Noma en fait |
| --- | --- | --- |
| [Drafting cité pour la capture](https://www.reddit.com/r/noteapps/comments/1e2mqor) et [captures Android de Drafting](https://www.noteapps.ca/drafting/#screenshots) | Démarrage directement dans l’écriture ; outils proches du texte, pas de configuration obligatoire. | Préserver le tap sur **+**, le widget et le raccourci de capture. Ne pas ajouter de choix imposé avant d’écrire. |
| [Discussion Android sur Notability](https://www.reddit.com/r/noteapps/comments/1y39big/whats_stopping_you_guys_to_take_matter_in_hand/) et [réglages Android officiels illustrés](https://support.gingerlabs.com/en-us/articles/16300123-android-settings) | Les utilisateurs veulent pouvoir dégager la surface d’écriture. L’application montre un contrôle facultatif de l’interface. | Adapter l’intention au dock de Noma, sans cacher la navigation système, Retour ou les erreurs de sauvegarde. |
| [Caliu proposé à la place de Simplenote](https://www.reddit.com/r/noteapps/comments/1xx4kf3/caliu_is_my_simplenote_replacement/) et [démo visuelle Caliu](https://caliuapp.com/) | Hiérarchie calme : extrait, titre et date séparés, écriture et lecture lisibles. | Garder les cartes Noma existantes et l’aperçu Markdown, plutôt que fabriquer un deuxième éditeur. |
| [Retrouver une note dans 200 notes](https://www.reddit.com/r/noteapps/comments/1xgld6l/how_do_you_guys_actually_organize_your_notes_so/) et [usages du téléphone](https://www.reddit.com/r/noteapps/comments/1p9rrxc/which_notetaking_apps_do_you_use_on_your_phone/) | Des lecteurs reviennent à la recherche plutôt que de retenir dans quel dossier se trouve chaque note. Témoignages, pas règle universelle. | Proposer le bon périmètre si la recherche dans les notes actives ne trouve rien, sans demander de retaper la requête. Pas de nouveau dossier forcé. |
| [Alternative à LiquidText : capture de YIP NOTE dans le fil](https://www.reddit.com/r/noteapps/comments/1y38vu6/best_alternative_to_liquid_text_for/) et [démonstrations LiquidText](https://www.liquidtext.net/features) | Sur grand écran, juxtaposer une source et ses notes ; ce sont deux références distinctes. | Explorer plus tard le saut vers un titre ou un passage sur téléphone, pas la reproduction d’un canevas tablette. |
| [Éparpillement et confiance](https://www.reddit.com/r/noteapps/comments/1uav2hj/notes_tasks_bookmarks_movies_everything_is/) | Capturer, être certain que c’est enregistré, puis retrouver. Le post décrit un besoin et un projet, pas un produit testé. | Ne pas transformer Noma en gestionnaire universel : garder le retour de sauvegarde, le mode hors ligne et une sortie JSON/Markdown. |

## Parcours appliqués

1. **Écrire immédiatement.** Accueil → **+** → éditeur → retour sauvegardé.
   Les raccourcis existants restent en place. Dans l’éditeur : **⋯ → Masquer
   les outils d’écriture**. Seul le dock disparaît. **Afficher les outils**
   le rétablit en un tap ; le texte, la sélection, la prévisualisation et la
   barre d’erreur ne sont pas remplacés.
2. **Retrouver sans savoir où la note est rangée.** Recherche → aucun résultat
   actif → **Voir les résultats dans les archives**, proposé seulement si au
   moins une note archivée correspond. Le même texte de recherche est
   conservé ; ouvrir une note puis revenir garde le périmètre Archives.
   Sans résultat dans les archives, le parcours de récupération ordinaire reste
   présent. Les extraits et accents insensibles à la casse étaient déjà gérés.
3. **Garder une copie et revenir sans perte.** Bibliothèque → import/export →
   vérifier une sauvegarde JSON → importer dans la Preview signée
   séparée si changement de paquet. Pas de désinstallation requise ; vérifier
   les données avant de retirer une ancienne version. Cette étape utilise le
   parcours de sauvegarde existant et la [livraison Preview](PREVIEW_UPDATES.md),
   pas une nouvelle synchronisation.

## Feuille de route Noma

Le découpage s’inspire de la [roadmap publique de Caliu](https://caliuapp.com/roadmap)
(maintenant / ensuite / exploratoire) et de celle de
[Notesnook](https://notesnook.com/roadmap) (statuts explicites ; recherche et
export traités comme des capacités distinctes). Le
[cycle de publication de Joplin](https://joplinapp.org/help/about/release_cycle/)
sert de référence pour séparer validation et diffusion, pas pour promettre les
fonctionnalités de Joplin.

| Horizon | Livrable Noma | Preuve attendue |
| --- | --- | --- |
| **Maintenant** | Écriture sans dock, recherche vers l’archive, protection du brouillon. | Tests Android : aller-retour recherche/archives sans perte de requête ; affichage du dock réversible ; erreur et brouillon conservés. App Updates distinct tant que signature et publication ne sont pas validées. |
| **Ensuite** | Saut vers un titre dans le Markdown et export par lot en format ouvert. | Navigation au tap et au clavier, retour intact à la sélection ; aller-retour d’un lot avec titres, Unicode et notes archivées préservés. |
| **À explorer** | Rangement léger si la recherche ne suffit pas : étiquettes ou vues enregistrées, pas les deux par défaut. | Comparer trois tâches réelles de recherche à la version sans classement ; ne pas créer de données ou de dossiers que l’utilisateur n’a pas demandés. |

Pas de dates promises, de synchronisation ajoutée par défaut ni d’obligation de
quitter son éditeur pour écrire. Les tests de cette branche restent à lire dans
la CI ; des captures tierces et des maquettes ne constituent pas une validation
sur le Pixel ni une publication.

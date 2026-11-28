/** The other mi. apps (the family table in the mi-brand skill). Every one's site follows the family's pattern
 *  (mi-app-hub.github.io/mi-<app>/, its icon at icon.png there), including the ones not published yet. */
export const MORE_APPS = [
  ["browser", "A simple, private browser built around one Pill"],
  ["budget", "Your purchases, budgets and subscriptions, private on your phone"],
  ["edits", "A simple, private video and audio editor"],
  ["sports", "Live scores for the teams, players and leagues you follow"],
  ["weather", "Every detail of the weather where you are, all inside the app"],
].map(([slug, line]) => ({
  name: `mi. ${slug[0].toUpperCase()}${slug.slice(1)}`, line,
  site: `https://mi-app-hub.github.io/mi-${slug}/`, icon: `https://mi-app-hub.github.io/mi-${slug}/icon.png`,
}));

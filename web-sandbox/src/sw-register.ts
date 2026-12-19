/** Registers the offline service worker in production builds only (the dev server must never be cached). */
export function registerServiceWorker(): void {
  if (!import.meta.env.PROD || !("serviceWorker" in navigator)) return;
  window.addEventListener("load", () => {
    navigator.serviceWorker.register("./sw.js").catch(() => {
      // Offline caching is an enhancement: the app works without it, so a refusal is not an error to show.
    });
  });
}

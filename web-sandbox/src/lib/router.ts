/** Tiny hash router: static-host friendly (no server rewrites), with a real not-found route. */
import { useEffect, useState } from "react";

export const ROUTES = [
  { id: "lab", path: "/", label: "Lab", title: "Lab" },
  { id: "question", path: "/question", label: "Solve a question", title: "Solve a question" },
  { id: "benchmarks", path: "/benchmarks", label: "Benchmarks", title: "Benchmarks" },
] as const;

export type RouteId = (typeof ROUTES)[number]["id"] | "notfound";

export interface Route {
  id: RouteId;
  /** The normalised path, e.g. "/question". */
  path: string;
}

export function parseHash(hash: string): Route {
  const raw = hash.replace(/^#/, "").split("?")[0] ?? "";
  const path = raw === "" ? "/" : raw.startsWith("/") ? raw.replace(/\/+$/, "") || "/" : `/${raw}`;
  const hit = ROUTES.find((r) => r.path === path);
  return hit ? { id: hit.id, path } : { id: "notfound", path };
}

export const hrefFor = (path: string): string => `#${path}`;

export function useRoute(): Route {
  const [route, setRoute] = useState<Route>(() => parseHash(window.location.hash));
  useEffect(() => {
    const onHash = () => setRoute(parseHash(window.location.hash));
    window.addEventListener("hashchange", onHash);
    return () => window.removeEventListener("hashchange", onHash);
  }, []);
  return route;
}

export const titleFor = (route: Route): string => {
  const hit = ROUTES.find((r) => r.id === route.id);
  return `${route.id === "notfound" ? "Page not found" : (hit?.title ?? "Lab")} · PrayogLens Predict`;
};

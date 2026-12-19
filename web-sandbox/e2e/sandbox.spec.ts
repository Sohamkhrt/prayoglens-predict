import AxeBuilder from "@axe-core/playwright";
import { expect, test, type Page } from "@playwright/test";
import { readFile } from "node:fs/promises";

const AXE_TAGS = ["wcag2a", "wcag2aa", "wcag2aaa", "wcag21a", "wcag21aa", "wcag21aaa", "best-practice"];

/** Collects console errors, page errors and any request that leaves this origin. */
function watch(page: Page) {
  const problems: string[] = [];
  const external: string[] = [];
  page.on("console", (m) => {
    if (m.type() === "error") problems.push(`console: ${m.text()}`);
  });
  page.on("pageerror", (e) => problems.push(`pageerror: ${e.message}`));
  page.on("request", (r) => {
    const url = new URL(r.url());
    if (!["127.0.0.1", "localhost"].includes(url.hostname) && !["data:", "blob:"].includes(url.protocol)) external.push(r.url());
  });
  return { problems, external };
}

async function axe(page: Page, label: string) {
  const results = await new AxeBuilder({ page }).withTags(AXE_TAGS).analyze();
  const summary = results.violations.map((v) => `${v.id} (${v.impact}): ${v.nodes.map((n) => n.target.join(" ")).join(", ")}`);
  expect(summary, `${label} axe violations`).toEqual([]);
}

async function noHorizontalOverflow(page: Page, label: string) {
  const [scroll, inner] = await page.evaluate(() => [document.documentElement.scrollWidth, window.innerWidth]);
  expect(scroll, `${label}: page is ${scroll}px wide in a ${inner}px viewport`).toBeLessThanOrEqual(inner);
}

async function runToResult(page: Page) {
  await page.getByRole("button", { name: "Run the experiment" }).click();
  const skip = page.getByRole("button", { name: "Skip to result" });
  if (await skip.isVisible().catch(() => false)) await skip.click().catch(() => undefined);
  await expect(page.getByText("Residuals (exact JSON)", { exact: true })).toBeVisible({ timeout: 15_000 });
}

for (const width of [320, 1440]) {
  test(`judge flow at ${width}px: predict, observe, explain, what-if, lab card`, async ({ page }) => {
    const w = watch(page);
    await page.setViewportSize({ width, height: width === 320 ? 720 : 900 });
    await page.goto("/");
    await expect(page.getByRole("heading", { level: 1, name: "PrayogLens Predict" })).toBeVisible();
    await noHorizontalOverflow(page, `${width}px start`);
    await axe(page, `${width}px start`);

    if (width === 1440) {
      // Above the fold on a laptop screen: all three steps and the Run button are visible.
      for (const name of ["Predict", "Observe", "Explain"]) {
        const box = await page.getByRole("heading", { level: 2, name }).boundingBox();
        expect(box!.y + box!.height, `${name} heading above the fold`).toBeLessThan(900);
      }
      const run = await page.getByRole("button", { name: "Run the experiment" }).boundingBox();
      expect(run!.y + run!.height).toBeLessThan(900);
    }

    // Slider prediction (keyboard-accessible alternative to drawing).
    const slider = page.getByRole("slider");
    await slider.fill("90");
    await expect(page.getByText("each bounce keeps 90% of the one before.")).toBeVisible();
    await page.getByRole("radio", { name: "Same" }).check();

    await runToResult(page);
    await expect(page.getByText("No-loss expectation")).toBeVisible();
    await expect(page.getByText("Your Intuition vs. Nature")).toBeVisible();
    const residuals = await openResiduals(page);
    const parsed = JSON.parse(residuals) as { misconceptionCode: string; sketchRmse: number };
    expect(parsed.misconceptionCode).toBe("ENERGY_CONSERVATION_ASSUMED");
    expect(parsed.sketchRmse).toBeGreaterThan(0);
    await noHorizontalOverflow(page, `${width}px explained`);
    await axe(page, `${width}px explained`);

    // What-If: switch the floor to carpet; the camera takes over and the restitution changes.
    await page.getByRole("button", { name: "What if the floor were carpet?" }).click();
    await expect(page.getByText("What-If: What if the floor were carpet?")).toBeVisible();
    await expect(page.getByRole("listitem").filter({ hasText: "Only 1 bounce sound(s) detected" })).toBeVisible({ timeout: 15_000 });
    await expect(page.getByRole("row", { name: /Restitution e 0\.55/ })).toBeVisible();
    await page.getByRole("button", { name: "Back to my run" }).click();
    await expect(page.getByRole("row", { name: /Restitution e 0\.78/ })).toBeVisible({ timeout: 15_000 });

    // Lab Card download: offline HTML, no scripts.
    const [download] = await Promise.all([
      page.waitForEvent("download"),
      page.getByRole("button", { name: "Download Lab Card (offline HTML)" }).click(),
    ]);
    const html = await readFile(await download.path(), "utf8");
    expect(html).toContain("<!DOCTYPE html>");
    expect(html).not.toMatch(/<script/i);
    expect(html.length).toBeLessThan(30 * 1024);

    expect(w.problems).toEqual([]);
    expect(w.external, "requests outside this site").toEqual([]);
  });
}

test("pendulum: large-angle breakdown, then the 10° what-if", async ({ page }) => {
  const w = watch(page);
  await page.goto("/");
  await page.getByRole("button", { name: "Pendulum" }).click();
  await runToResult(page);
  await expect(page.getByText("Wide-swing effect")).toBeVisible();
  await expect(page.getByRole("row", { name: /Release angle 28°/ })).toBeVisible();
  await page.getByRole("button", { name: "What if I released from 10°?" }).click();
  await expect(page.getByRole("row", { name: /Release angle 10°/ })).toBeVisible({ timeout: 15_000 });
  await axe(page, "pendulum");
  expect(w.problems).toEqual([]);
  expect(w.external).toEqual([]);
});

test("drawing a prediction on the canvas replaces the slider", async ({ page }) => {
  await page.goto("/");
  const pad = page.getByRole("img", { name: /Prediction drawing area/ });
  const box = (await pad.boundingBox())!;
  await page.mouse.move(box.x + 30, box.y + 30);
  await page.mouse.down();
  for (let i = 1; i <= 20; i++) {
    const x = box.x + 30 + ((box.width - 60) * i) / 20;
    const y = box.y + 30 + (box.height - 60) * Math.abs(Math.sin((i / 20) * Math.PI * 2.5));
    await page.mouse.move(x, y);
  }
  await page.mouse.up();
  await expect(page.getByText("Using your drawn curve.")).toBeVisible();
  await runToResult(page);
  const parsed = JSON.parse(await openResiduals(page)) as { sketchRmse: number | null };
  expect(parsed.sketchRmse).not.toBeNull();
});

for (const width of [320, 1440]) {
  test(`benchmarks tab at ${width}px`, async ({ page }) => {
    const w = watch(page);
    await page.setViewportSize({ width, height: 800 });
    await page.goto("/#/benchmarks");
    await expect(page.getByRole("heading", { level: 2, name: "Benchmarks" })).toBeVisible();
    await expect(page.getByRole("heading", { name: "Solver accuracy (JVM, golden fixtures)" })).toBeVisible();
    await expect(page.getByRole("cell", { name: "g, pendulum 28°" })).toBeVisible();
    await expect(page.getByRole("link", { name: "Benchmarks" })).toHaveAttribute("aria-current", "page");
    await noHorizontalOverflow(page, `benchmarks ${width}px`);
    await axe(page, `benchmarks ${width}px`);
    expect(w.problems).toEqual([]);
    expect(w.external).toEqual([]);
  });
}

test("keeps working with the network cut after the first load", async ({ page, context }) => {
  await page.goto("/");
  await context.setOffline(true);
  await runToResult(page);
  await expect(page.getByText("Grounded facts", { exact: false })).toBeVisible();
  await context.setOffline(false);
});

for (const width of [1280, 390]) {
  test(`solve a typed textbook question at ${width}px`, async ({ page }) => {
    const { problems, external } = watch(page);
    await page.setViewportSize({ width, height: 900 });
    await page.emulateMedia({ reducedMotion: "reduce" });
    await page.goto("/#/question");
    await expect(page.getByRole("heading", { name: "Solve a textbook question" })).toBeVisible();
    await axe(page, `question ${width}px start`);

    await page.getByRole("textbox", { name: "Question", exact: true }).fill("A ball is dropped from a height of 2 m. If the coefficient of restitution is 0.8, find the height to which it rises after the third bounce.");
    await page.getByRole("button", { name: "Read question" }).click();
    await expect(page.getByRole("list", { name: "Answers" })).toContainText("0.524 m");
    await expect(page.getByText("The lab solvers agree with this answer.")).toBeVisible();
    await expect(page.getByRole("region", { name: "Intuition" })).toContainText("Intuition says");
    await noHorizontalOverflow(page, `question ${width}px solved`);
    await axe(page, `question ${width}px solved`);
    if (width === 1280) await page.screenshot({ path: "../docs/screenshots/web_question_bounce.png", fullPage: true });

    // A question with a missing value: the student fills it in.
    await page.getByRole("textbox", { name: "Question", exact: true }).fill("A ball is dropped from 4 m. Find the height after the second bounce.");
    await page.getByRole("button", { name: "Read question" }).click();
    await expect(page.getByText("some values are missing")).toBeVisible();
    await page.getByLabel("Coefficient of restitution e").fill("0.5");
    await page.getByRole("button", { name: "Solve with these values" }).click();
    await expect(page.getByRole("list", { name: "Answers" })).toContainText("0.250 m");

    // Outside the two experiments: an honest refusal, no answer.
    await page.getByRole("textbox", { name: "Question", exact: true }).fill("Two resistors of 4 ohm and 6 ohm are connected in series to a 10 V battery. Find the current.");
    await page.getByRole("button", { name: "Read question" }).click();
    await expect(page.getByText("only solves ball-bounce and pendulum problems")).toBeVisible();
    await expect(page.getByRole("list", { name: "Answers" })).toHaveCount(0);

    await page.getByRole("button", { name: "Pendulum: period and speed" }).click();
    await expect(page.getByRole("list", { name: "Answers" })).toContainText("s");
    await axe(page, `question ${width}px pendulum`);
    if (width === 1280) await page.screenshot({ path: "../docs/screenshots/web_question_pendulum.png", fullPage: true });
    expect(problems).toEqual([]);
    expect(external).toEqual([]);
  });
}

for (const width of [1280, 390]) {
  test(`NCERT question gets a solver-checked animated explanation at ${width}px`, async ({ page }) => {
    const { problems, external } = watch(page);
    await page.setViewportSize({ width, height: 900 });
    await page.emulateMedia({ reducedMotion: "reduce" });
    await page.goto("/#/question");
    await expect(page.getByRole("heading", { name: "Solve a textbook question" })).toBeVisible();

    await page.getByRole("button", { name: "NCERT: projectile range" }).click();
    await expect(page.getByRole("list", { name: "Answers" })).toContainText("35.3 m");
    await expect(page.getByRole("img", { name: /Animated explanation of Projectile motion/ })).toBeVisible();
    await expect(page.getByTestId("ncert-caption")).toContainText("Step");
    await expect(page.getByRole("button", { name: "1× speed" })).toBeVisible();
    await page.getByRole("button", { name: "1× speed" }).click();
    await expect(page.getByRole("button", { name: "0.5× speed" })).toBeVisible();
    await page.getByRole("slider", { name: "Scrub the animation" }).fill("0");
    await expect(page.getByTestId("ncert-caption")).toContainText("Step 1 of");
    await noHorizontalOverflow(page, `ncert ${width}px`);
    await axe(page, `ncert ${width}px solved`);

    // A blurry or ambiguous read asks for a retake instead of guessing.
    await page.getByRole("textbox", { name: "Question", exact: true }).fill("A car is accelerating at some rate for a while and then it goes somewhere.");
    await page.getByRole("button", { name: "Read question" }).click();
    await expect(page.getByRole("list", { name: "Answers" })).toHaveCount(0);
    expect(problems).toEqual([]);
    expect(external).toEqual([]);
  });
}

test("a refresh keeps the prediction, the finished run and the sound setting", async ({ page }) => {
  const w = watch(page);
  await page.goto("/");
  await page.getByRole("slider").fill("40");
  await page.getByRole("button", { name: /^Sound on/ }).click();
  await runToResult(page);
  await page.reload();
  await expect(page.getByRole("slider")).toHaveValue("40");
  await expect(page.getByRole("button", { name: /^Sound off/ })).toBeVisible();
  await expect(page.getByText("Residuals (exact JSON)", { exact: true })).toBeVisible();
  expect(w.problems).toEqual([]);
});

test("the question and its solution survive switching pages and refreshing", async ({ page }) => {
  await page.goto("/#/question");
  await page.getByRole("button", { name: /^Bounce: height after 3 bounces/ }).click();
  await expect(page.getByRole("heading", { name: /answer/i }).first()).toBeVisible();
  const text = await page.getByRole("textbox", { name: "Question" }).inputValue();
  await page.getByRole("link", { name: "Benchmarks" }).click();
  await page.getByRole("link", { name: "Solve a question" }).click();
  await page.reload();
  await expect(page.getByRole("textbox", { name: "Question" })).toHaveValue(text);
  await expect(page.getByRole("button", { name: "Clear" })).toBeVisible();
  await page.getByRole("button", { name: "Clear" }).click();
  await expect(page.getByRole("textbox", { name: "Question" })).toHaveValue("");
  await expect(page.getByRole("status").filter({ hasText: "Question cleared." })).toBeVisible();
});

test("an unknown route shows the not-found page, with a way home", async ({ page }) => {
  const w = watch(page);
  await page.goto("/#/nope");
  await expect(page.getByRole("heading", { level: 2, name: "Page not found" })).toBeVisible();
  await expect(page).toHaveTitle(/Page not found/);
  await axe(page, "not found");
  await page.getByRole("link", { name: "Back to the Lab" }).click();
  await expect(page.getByRole("heading", { level: 2, name: "Predict" })).toBeVisible();
  await expect(page).toHaveTitle(/^Lab/);
  expect(w.problems).toEqual([]);
});

test("keyboard shortcuts dialog opens with ? and closes with Escape", async ({ page }) => {
  await page.goto("/");
  await expect(page.getByRole("heading", { level: 2, name: "Predict" })).toBeVisible();
  await page.keyboard.press("?");
  const dialog = page.getByRole("dialog", { name: "Keyboard shortcuts" });
  await expect(dialog).toBeVisible();
  await axe(page, "shortcuts dialog");
  await page.keyboard.press("Escape");
  await expect(dialog).toBeHidden();
  await page.keyboard.press("2");
  await expect(page.getByRole("heading", { level: 2, name: "Solve a textbook question" })).toBeVisible();
});

test("the app is installable: manifest, icons and an offline service worker", async ({ page, request }) => {
  await page.goto("/");
  const href = await page.locator('link[rel="manifest"]').getAttribute("href");
  const manifest = await (await request.get(`/${href}`)).json();
  expect(manifest.display).toBe("standalone");
  expect(manifest.icons.some((i: { purpose: string }) => i.purpose === "maskable")).toBe(true);
  for (const icon of manifest.icons) expect((await request.get(`/${icon.src}`)).ok(), icon.src).toBe(true);
  await page.evaluate(() => navigator.serviceWorker.ready.then(() => true));
  await page.reload();
  expect(await page.evaluate(() => navigator.serviceWorker.controller !== null)).toBe(true);
  const keys = await page.evaluate(async () => (await caches.keys()).filter((k) => k.startsWith("prayoglens-")));
  expect(keys.length).toBe(1);
});

test("a first run offers a clear way to start from the Explain card", async ({ page }) => {
  await page.goto("/");
  await expect(page.getByText(/New here\?/)).toBeVisible();
  await page.getByRole("button", { name: "Run with the current prediction" }).click();
  const skip = page.getByRole("button", { name: "Skip to result" });
  if (await skip.isVisible().catch(() => false)) await skip.click().catch(() => undefined);
  await expect(page.getByText("Residuals (exact JSON)", { exact: true })).toBeVisible({ timeout: 15_000 });
});

async function openResiduals(page: import("@playwright/test").Page): Promise<string> {
  const pre = page.getByLabel("Residuals as JSON");
  if (!(await pre.isVisible())) await page.getByText("Residuals (exact JSON)", { exact: true }).click();
  return pre.innerText();
}

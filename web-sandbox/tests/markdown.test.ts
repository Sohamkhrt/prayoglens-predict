import { readFileSync } from "node:fs";
import { describe, expect, it } from "vitest";
import { parseInline, parseMarkdown } from "../src/benchmarks/markdown";

describe("markdown reader", () => {
  it("reads headings, tables, lists and code, and drops HTML comments", () => {
    const blocks = parseMarkdown("# T\n\npara **b** `c`\n\n| a | b |\n| --- | --- |\n| 1 | 2 |\n\n- x\n- y\n\n<!-- hidden -->\n```bash\nrun\n```\n");
    expect(blocks.map((b) => b.kind)).toEqual(["heading", "paragraph", "table", "list", "code"]);
    expect(JSON.stringify(blocks)).not.toContain("hidden");
  });

  it("parses inline marks", () => {
    expect(parseInline("a `b` **c** _d_")).toEqual([
      { kind: "text", text: "a " },
      { kind: "code", text: "b" },
      { kind: "text", text: " " },
      { kind: "strong", text: "c" },
      { kind: "text", text: " " },
      { kind: "em", text: "d" },
    ]);
  });

  it("renders every table row of docs/BENCHMARKS.md", () => {
    const md = readFileSync(new URL("../../docs/BENCHMARKS.md", import.meta.url), "utf8");
    const tables = parseMarkdown(md).filter((b) => b.kind === "table");
    const sourceRows = md.split("\n").filter((l) => l.trim().startsWith("|") && !/^\s*\|\s*-/.test(l)).length;
    const parsedRows = tables.reduce((n, t) => n + (t.kind === "table" ? t.rows.length + 1 : 0), 0);
    expect(tables.length).toBeGreaterThanOrEqual(2);
    expect(parsedRows).toBe(sourceRows);
  });
});

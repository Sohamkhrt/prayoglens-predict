import type { ReactNode } from "react";
import benchmarksMd from "../../../docs/BENCHMARKS.md?raw";
import { parseMarkdown, type Block, type Inline } from "./markdown";

function inlines(xs: Inline[]): ReactNode[] {
  return xs.map((x, i) => {
    switch (x.kind) {
      case "code":
        return <code key={i}>{x.text}</code>;
      case "strong":
        return <strong key={i}>{x.text}</strong>;
      case "em":
        return <em key={i}>{x.text}</em>;
      default:
        return <span key={i}>{x.text}</span>;
    }
  });
}

function block(b: Block, i: number, tableNo: number): ReactNode {
  switch (b.kind) {
    case "heading": {
      // Page title is the h1; document headings shift down one level.
      const level = Math.min(6, b.level + 1);
      const Tag = `h${level}` as "h2";
      return <Tag key={i}>{inlines(b.inlines)}</Tag>;
    }
    case "paragraph":
      return <p key={i}>{inlines(b.inlines)}</p>;
    case "list":
      return (
        <ul key={i}>
          {b.items.map((it, j) => (
            <li key={j}>{inlines(it)}</li>
          ))}
        </ul>
      );
    case "code":
      return (
        <pre key={i} className="json" tabIndex={0}>
          {b.text}
        </pre>
      );
    case "table":
      return (
        <div className="table-wrap" key={i} tabIndex={0} role="region" aria-label={`Benchmark table ${tableNo}`}>
          <table className="facts">
            <thead>
              <tr>
                {b.header.map((h, j) => (
                  <th key={j} scope="col">
                    {inlines(h)}
                  </th>
                ))}
              </tr>
            </thead>
            <tbody>
              {b.rows.map((row, j) => (
                <tr key={j}>
                  {row.map((c, k) => (
                    <td key={k}>{inlines(c)}</td>
                  ))}
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      );
  }
}

export function BenchmarksPage() {
  const blocks = parseMarkdown(benchmarksMd).filter((b, i) => !(i === 0 && b.kind === "heading"));
  return (
    <article className="card doc" aria-labelledby="bench-h">
      <h2 id="bench-h">Benchmarks</h2>
      <p className="hint">
        Rendered at build time from <code>docs/BENCHMARKS.md</code> in the repository. Nothing here is typed by hand into the web app.
      </p>
      {blocks.map((b, i) => block(b, i, blocks.slice(0, i + 1).filter((x) => x.kind === "table").length))}
    </article>
  );
}

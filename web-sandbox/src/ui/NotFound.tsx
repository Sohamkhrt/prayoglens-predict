import { hrefFor } from "../lib/router";

export function NotFound({ path }: { path: string }) {
  return (
    <section className="card notice" aria-labelledby="nf-h">
      <h2 id="nf-h" tabIndex={-1} data-route-heading>
        Page not found
      </h2>
      <p>
        There is no page at <code>{path}</code>. The lab, the question solver and the benchmarks are all one tap away.
      </p>
      <div className="row">
        <a className="btn primary linkbtn" href={hrefFor("/")}>
          Back to the Lab
        </a>
        <a className="btn secondary linkbtn" href={hrefFor("/question")}>
          Solve a question
        </a>
      </div>
    </section>
  );
}

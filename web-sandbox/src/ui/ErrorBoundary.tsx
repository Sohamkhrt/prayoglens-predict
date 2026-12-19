import { Component, type ErrorInfo, type ReactNode } from "react";
import { clearStored } from "../lib/storage";

interface Props {
  children: ReactNode;
  /** Changing this value (for example the route) clears a previous error. */
  resetKey?: string;
}
interface State {
  error: Error | null;
  key?: string;
}

/** Last line of defence: a crashed view shows a recovery card instead of a blank page. */
export class ErrorBoundary extends Component<Props, State> {
  state: State = { error: null, key: this.props.resetKey };

  static getDerivedStateFromError(error: Error): Partial<State> {
    return { error };
  }

  static getDerivedStateFromProps(props: Props, state: State): Partial<State> | null {
    return props.resetKey !== state.key ? { error: null, key: props.resetKey } : null;
  }

  componentDidCatch(_error: Error, _info: ErrorInfo): void {
    // Surfaced in the UI below; the sandbox deliberately sends no telemetry.
  }

  render(): ReactNode {
    if (this.state.error === null) return this.props.children;
    return (
      <section className="card notice" role="alert" aria-labelledby="err-h">
        <h2 id="err-h">Something went wrong in this view</h2>
        <p>Your work on the other pages is safe. You can try again, or reset the saved session if the problem keeps coming back.</p>
        <div className="row">
          <button type="button" className="btn primary" onClick={() => this.setState({ error: null })}>
            Try again
          </button>
          <button
            type="button"
            className="btn secondary"
            onClick={() => {
              clearStored();
              window.location.reload();
            }}
          >
            Reset saved session
          </button>
        </div>
        <details>
          <summary>Technical detail</summary>
          <pre className="json">{this.state.error.message}</pre>
        </details>
      </section>
    );
  }
}

import { Component, type ErrorInfo, type ReactNode } from 'react';
import { isRouteErrorResponse, useRouteError } from 'react-router';

interface ErrorBoundaryProps {
  children: ReactNode;
}

interface ErrorBoundaryState {
  error: Error | null;
}

function ErrorFallback({ error, onReset }: { error: unknown; onReset?: () => void }) {
  const message = isRouteErrorResponse(error)
    ? `${error.status} ${error.statusText || 'Page error'}`
    : error instanceof Error
      ? error.message
      : 'An unexpected error occurred.';

  return (
    <div className="flex min-h-[60vh] flex-col items-center justify-center gap-4 px-6 text-center">
      <div className="max-w-md space-y-2">
        <h1 className="text-xl font-semibold text-primary">Something went wrong</h1>
        <p className="text-sm text-secondary break-words">{message}</p>
      </div>
      <div className="flex flex-wrap items-center justify-center gap-3">
        {onReset && (
          <button
            type="button"
            onClick={onReset}
            className="rounded-full bg-accent px-4 py-2 text-sm font-medium text-white transition hover:opacity-90"
          >
            Try again
          </button>
        )}
        <a
          href="/home"
          className="rounded-full border border-white/15 bg-white/5 px-4 py-2 text-sm font-medium text-primary transition hover:bg-white/10"
        >
          Go Home
        </a>
        <button
          type="button"
          onClick={() => window.location.reload()}
          className="rounded-full border border-white/15 bg-white/5 px-4 py-2 text-sm font-medium text-primary transition hover:bg-white/10"
        >
          Reload
        </button>
      </div>
    </div>
  );
}

/** Catches unexpected render/lifecycle errors so the entire web app never collapses to a blank screen. */
export class ErrorBoundary extends Component<ErrorBoundaryProps, ErrorBoundaryState> {
  override state: ErrorBoundaryState = { error: null };

  static getDerivedStateFromError(error: Error): ErrorBoundaryState {
    return { error };
  }

  override componentDidCatch(error: Error, info: ErrorInfo): void {
    console.error('Ame UI error boundary caught:', error, info.componentStack);
  }

  override render() {
    if (this.state.error) {
      return <ErrorFallback error={this.state.error} onReset={() => this.setState({ error: null })} />;
    }
    return this.props.children;
  }
}

/** Route-level errorElement for react-router. */
export function RouteErrorFallback() {
  const error = useRouteError();
  return <ErrorFallback error={error} />;
}

import { ArrowUpRight, ChevronLeft, ChevronsUpDown, User } from 'lucide-react';
import { useCallback, useState } from 'react';
import { useLocation, useNavigate } from 'react-router';
import { Menu, MenuHeader, MenuItem, MenuSeparator } from '@/components/Menu';
import { hasProxy, isExtensionActive } from '@/extension/transport';
import { useRefreshYtAuth, useSelectChannel, useSetConnected, useSetProxyYtCookie, useYtAuth } from '@/extension/useYtAuth';
import { usePresence } from '@/lib/usePresence';

const SIGN_IN_URL = 'https://accounts.google.com/ServiceLogin?service=youtube&continue=https://music.youtube.com/';

const ROOT_TABS = new Set(['/', '/home', '/new', '/explore', '/library', '/search', '/settings']);

const controlPill =
  'pointer-events-auto grid size-11 place-items-center rounded-full glass-material border border-black/8 shadow-[0_4px_16px_rgba(0,0,0,0.12)] transition-transform duration-150 ease-out active:scale-92 dark:border-white/10 dark:shadow-[0_4px_18px_rgba(0,0,0,0.45)]';

function Avatar({ src, name, size }: { src: string | null; name: string; size: number }) {
  return src ? (
    <img
      className="rounded-full object-cover ring-1 ring-black/10 dark:ring-white/15"
      src={src}
      alt=""
      width={size}
      height={size}
      referrerPolicy="no-referrer"
    />
  ) : (
    <span
      className="inline-grid place-items-center rounded-full bg-quinary type-label-medium text-primary"
      style={{ width: size, height: size }}
      aria-hidden="true"
    >
      {name.slice(0, 1).toUpperCase()}
    </span>
  );
}

function TopAccountControl() {
  const status = useYtAuth();
  const select = useSelectChannel();
  const connect = useSetConnected();
  const refresh = useRefreshYtAuth();
  const setProxyCookie = useSetProxyYtCookie();
  const [anchor, setAnchor] = useState<HTMLElement | null>(null);
  const close = useCallback(() => setAnchor(null), []);

  if (status.state !== 'ready') {
    return (
      <div className={`${controlPill} opacity-70`} aria-hidden="true">
        <User size={20} className="text-secondary" />
      </div>
    );
  }

  const { auth } = status;

  if (!auth.browserSignedIn) {
    if (!isExtensionActive() && hasProxy()) {
      return (
        <button
          type="button"
          className="pointer-events-auto h-9 rounded-pill bg-key px-3.5 type-label-medium text-white shadow-[0_4px_16px_rgba(250,45,72,0.3)] transition-transform duration-150 ease-out hover:brightness-110 active:scale-95"
          onClick={() => {
            const cookie = window.prompt('Paste your music.youtube.com Cookie header (must include SAPISID):');
            if (cookie?.trim()) setProxyCookie.mutate(cookie.trim());
          }}
        >
          Sign In
        </button>
      );
    }
    return (
      <a
        className="pointer-events-auto inline-flex h-9 items-center rounded-pill bg-key px-3.5 type-label-medium text-white shadow-[0_4px_16px_rgba(250,45,72,0.3)] transition-transform duration-150 ease-out hover:brightness-110 active:scale-95"
        href={SIGN_IN_URL}
        target="_blank"
        rel="noreferrer"
      >
        Sign In
      </a>
    );
  }

  if (!auth.connected) {
    return (
      <button
        type="button"
        className="pointer-events-auto h-9 rounded-pill bg-key px-3.5 type-label-medium text-white transition-transform duration-150 ease-out active:scale-95 disabled:opacity-60"
        onClick={() => connect.mutate(true)}
        disabled={connect.isPending}
      >
        Connect YT
      </button>
    );
  }

  if (!auth.active) {
    return (
      <button
        type="button"
        title={auth.problem ?? undefined}
        className="pointer-events-auto h-9 rounded-pill bg-surface-variant px-3.5 type-label-medium text-primary transition-transform duration-150 ease-out active:scale-95 disabled:opacity-60"
        onClick={() => refresh.mutate()}
        disabled={refresh.isPending}
      >
        {refresh.isPending ? 'Reading…' : 'Retry Sign-In'}
      </button>
    );
  }

  const active = auth.active;
  const multiple = auth.accounts.flatMap((a) => a.channels).length > 1;

  return (
    <>
      <button
        type="button"
        className={controlPill}
        aria-label={`Account: ${active.name}`}
        aria-haspopup="menu"
        aria-expanded={anchor !== null}
        onClick={(e) => setAnchor(anchor ? null : e.currentTarget)}
      >
        <Avatar src={active.avatarUrl} name={active.name} size={28} />
      </button>
      {anchor && (
        <Menu anchor={anchor} placement="below-end" onClose={close} label="Account">
          {auth.accounts.map((account) => (
            <div key={account.authUser} role="group" aria-label={account.email ?? account.name}>
              <MenuHeader>{account.email ?? account.name}</MenuHeader>
              {account.channels.map((channel) => (
                <MenuItem
                  key={channel.id}
                  checked={channel.id === active.id}
                  icon={<Avatar src={channel.avatarUrl} name={channel.name} size={20} />}
                  trailing={channel.brand ? 'Brand' : multiple ? <ChevronsUpDown size={12} /> : undefined}
                  onSelect={() => {
                    close();
                    if (channel.id !== active.id) select.mutate(channel.id);
                  }}
                >
                  {channel.name}
                </MenuItem>
              ))}
            </div>
          ))}
          <MenuSeparator />
          <MenuItem
            onSelect={() => {
              close();
              window.open(SIGN_IN_URL.replace('ServiceLogin', 'AddSession'), '_blank', 'noreferrer');
            }}
            trailing={<ArrowUpRight size={13} />}
          >
            Add Account
          </MenuItem>
          <MenuItem
            destructive
            onSelect={() => {
              close();
              connect.mutate(false);
            }}
          >
            Disconnect from Ame
          </MenuItem>
        </Menu>
      )}
    </>
  );
}

/**
 * Mobile floating frosted top bar (FrostedTopBar.kt):
 * 44px circular back button on subpages, 44px circular account avatar on the right.
 */
export function FrostedTopBar() {
  const { pathname } = useLocation();
  const navigate = useNavigate();
  const isRoot = ROOT_TABS.has(pathname);
  const backPresence = usePresence(!isRoot, 140);

  return (
    <header className="pointer-events-none fixed inset-x-0 top-0 z-(--z-web-chrome) flex h-(--top-bar-height) items-center justify-between px-4 pt-[env(safe-area-inset-top)]">
      <div>
        {backPresence.mounted && (
          <button
            type="button"
            aria-label="Back"
            onClick={() => navigate(-1)}
            className={`${controlPill} motion-reduce:animate-none ${
              backPresence.exiting ? 'pointer-events-none animate-menu-out' : 'animate-zoom'
            }`}
          >
            <ChevronLeft size={22} strokeWidth={2.2} className="-ml-0.5 text-primary" />
          </button>
        )}
      </div>
      <TopAccountControl />
    </header>
  );
}

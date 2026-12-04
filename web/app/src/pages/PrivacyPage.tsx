import { PageHeader } from '@/components/PageHeader';
import { PrefetchLink } from '@/components/PrefetchLink';
import { settingsUi } from './settingsStyles';

export default function PrivacyPage() {
  return (
    <div className={settingsUi.centered}>
      <PageHeader title="Privacy Policy" />
      <div className={settingsUi.body}>
        <p className={settingsUi.footer}>
          Last updated: December 5, 2026 · Contact:{' '}
          <a href="mailto:abhi3hekk@gmail.com" className={settingsUi.inlineLink}>
            abhi3hekk@gmail.com
          </a>
        </p>

        <h2 className={settingsUi.sectionHeader}>Overview</h2>
        <section className={settingsUi.group}>
          <div className="px-4 py-3.5 type-body-tall text-secondary space-y-2.5">
            <p>
              Ame (<strong className="text-primary">Ame Music</strong>) is an open-source YouTube Music client published
              under the GNU General Public License v3.0 (GPL-3.0). Ame has no advertising SDKs, does not sell or rent
              personal data, and only connects to external services that you explicitly enable.
            </p>
          </div>
        </section>

        <h2 className={settingsUi.sectionHeader}>Google Account &amp; Google Drive Backup</h2>
        <section className={settingsUi.group}>
          <div className="px-4 py-3.5 type-body-tall text-secondary space-y-2.5">
            <p>
              When you choose to connect <strong className="text-primary">Google Drive Backup</strong> in Settings, Ame
              requests strictly limited OAuth scopes:
            </p>
            <ul className="list-disc ps-5 space-y-1">
              <li>
                <strong className="text-primary">drive.appdata</strong> — reads and writes Ame backup snapshots only
                inside your private, hidden Google Drive Application Data folder. Ame cannot view, modify, or access any
                other files or folders in your Google Drive.
              </li>
              <li>
                <strong className="text-primary">userinfo.email &amp; userinfo.profile</strong> — reads your Google
                display name, email address, and profile avatar solely to show your signed-in account inside Settings and
                bind Drive sync to the chosen account.
              </li>
            </ul>
            <p>
              Backup files contain your app preferences, local and offline playlists, listening statistics, and Listening
              Age data so you can restore them across installs or devices. You can disconnect your Google account or
              delete backups at any time from Settings.
            </p>
            <p>
              Ame&apos;s use and transfer of information received from Google APIs adheres to the Google API Services
              User Data Policy, including the Limited Use requirements.
            </p>
          </div>
        </section>

        <h2 className={settingsUi.sectionHeader}>Optional Features &amp; Integrations</h2>
        <section className={settingsUi.group}>
          <div className="px-4 py-3.5 type-body-tall text-secondary space-y-2.5">
            <p>
              <strong className="text-primary">YouTube Music, Spotify, Last.fm, ListenBrainz &amp; Discord:</strong>{' '}
              Credentials stay on your device (encrypted storage in the Android app or your local browser extension). Track
              activity is shared with scrobbling or Rich Presence providers only while enabled by you.
            </p>
            <p>
              <strong className="text-primary">Listen Together:</strong> Your chosen display nickname and synced queue
              actions are sent only to the party server you choose to join.
            </p>
            <p>
              <strong className="text-primary">Live Sky Background Location:</strong> Location permission is requested
              only if you enable Live Sky Background in Theme settings to fetch local weather and solar phase; Ame
              falls back to your device clock if denied.
            </p>
            <p>
              <strong className="text-primary">Crash Reporting:</strong> Automatic crash reporting (Sentry) is disabled
              at startup and only reports diagnostics if you explicitly opt in from Settings.
            </p>
          </div>
        </section>

        <h2 className={settingsUi.sectionHeader}>More</h2>
        <section className={settingsUi.group}>
          <PrefetchLink to="/terms" className={`${settingsUi.integrationPlain} ${settingsUi.linkRow}`}>
            <span className={settingsUi.integrationName}>Terms of Service</span>
            <span className={settingsUi.value}>View terms</span>
          </PrefetchLink>
        </section>
      </div>
    </div>
  );
}

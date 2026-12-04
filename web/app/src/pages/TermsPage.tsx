import { PageHeader } from '@/components/PageHeader';
import { PrefetchLink } from '@/components/PrefetchLink';
import { settingsUi } from './settingsStyles';

export default function TermsPage() {
  return (
    <div className={settingsUi.centered}>
      <PageHeader title="Terms of Service" />
      <div className={settingsUi.body}>
        <p className={settingsUi.footer}>
          Last updated: December 5, 2026 · Contact:{' '}
          <a href="mailto:abhi3hekk@gmail.com" className={settingsUi.inlineLink}>
            abhi3hekk@gmail.com
          </a>
        </p>

        <h2 className={settingsUi.sectionHeader}>1. Open-Source Software</h2>
        <section className={settingsUi.group}>
          <div className="px-4 py-3.5 type-body-tall text-secondary space-y-2.5">
            <p>
              Ame (<strong className="text-primary">Ame Music</strong>) is free, open-source software distributed under
              the GNU General Public License v3.0 (GPL-3.0). The software is provided &ldquo;as is&rdquo; without
              warranty of any kind.
            </p>
          </div>
        </section>

        <h2 className={settingsUi.sectionHeader}>2. Third-Party Services</h2>
        <section className={settingsUi.group}>
          <div className="px-4 py-3.5 type-body-tall text-secondary space-y-2.5">
            <p>
              Ame is an independent client and is not affiliated with, endorsed by, or connected to YouTube, Google,
              Spotify, Apple, Last.fm, ListenBrainz, or Discord. When you connect third-party accounts or Google Drive
              Backup, your use remains subject to those providers&apos; respective terms.
            </p>
          </div>
        </section>

        <h2 className={settingsUi.sectionHeader}>3. User Data &amp; Backups</h2>
        <section className={settingsUi.group}>
          <div className="px-4 py-3.5 type-body-tall text-secondary space-y-2.5">
            <p>
              All backups created with Google Drive Backup are stored inside your own Google account&apos;s private
              Application Data folder. You retain full ownership and control over your backups and connected accounts.
            </p>
          </div>
        </section>

        <h2 className={settingsUi.sectionHeader}>More</h2>
        <section className={settingsUi.group}>
          <PrefetchLink to="/privacy" className={`${settingsUi.integrationPlain} ${settingsUi.linkRow}`}>
            <span className={settingsUi.integrationName}>Privacy Policy</span>
            <span className={settingsUi.value}>View policy</span>
          </PrefetchLink>
        </section>
      </div>
    </div>
  );
}

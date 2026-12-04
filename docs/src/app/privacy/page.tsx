"use client";

import { Navbar } from "@/components/navbar";
import { Footer } from "@/components/footer";

const UPDATED = "November 24, 2026";

function Section({ title, children }: { title: string; children: React.ReactNode }) {
  return (
    <section className="space-y-3">
      <h2 className="text-xl sm:text-2xl font-bold tracking-tight">{title}</h2>
      <div className="space-y-3 text-base leading-relaxed text-on-surface-variant">{children}</div>
    </section>
  );
}

export default function Privacy() {
  return (
    <main className="min-h-screen bg-surface-container-low text-on-surface transition-colors duration-300 overflow-x-hidden">
      <Navbar />
      <div className="pt-24 sm:pt-32 pb-20 px-6">
        <article className="max-w-3xl mx-auto space-y-12">
          <header className="space-y-4">
            <h1 className="text-4xl sm:text-6xl font-extrabold tracking-tighter">
              Privacy <span className="text-primary italic">Policy</span>
            </h1>
            <p className="text-sm text-on-surface-variant font-medium">Last updated {UPDATED}</p>
            <p className="text-lg leading-relaxed text-on-surface-variant">
              mi. Notes collects no personal data. There&apos;s no mi. Notes account to make, and no analytics, ads or crash reporters.
              The one sign-in there is, your own Google account, happens only if you turn on Sync with Google Drive (below).
              Everything you write stays on your device.
            </p>
          </header>

          <Section title="What stays on your device">
            <p>
              Everything you write: your notes, folders, pictures and PDFs you attach, reminders, earlier versions of your notes, and settings. They are stored in the app&apos;s private
              storage on your phone and nowhere else. You can delete them at any time with Settings → Backup &amp; Reset →
              Wipe All Data, or by uninstalling mi. Notes.
            </p>
            <p>
              They leave your phone only when you choose to: sharing a note, exporting a backup or Markdown files, or
              copying text, or turning on Sync with Google Drive. Exports are saved only where you choose to save them.
            </p>
            <p>
              Scanning text reads the picture on your phone; neither the picture nor its text is sent anywhere. A photo
              taken with your camera app for a scan is deleted as soon as its text has been read.
            </p>
          </Section>

          <Section title="Connections mi. makes">
            <p>To <strong>GitHub</strong> (api.github.com):</p>
            <ul className="list-disc pl-6 space-y-2">
              <li>
                To check whether a newer version of mi. Notes is available, at most every 12 hours, and when you tap Check
                for Updates in Settings → About. It sends nothing about you or your notes; GitHub sees an ordinary request
                for the latest release.
              </li>
              <li>To download the new version, if you choose Install.</li>
              <li>After an update, to fetch that version&apos;s release notes for What&apos;s New.</li>
            </ul>
            <p>
              GitHub receives your IP address and basic device information, as with any web request, under its own
              privacy policy.
            </p>
            <p>
              To <strong>Google</strong>, only if you turn on <strong>Sync with Google Drive</strong> (Settings → Backup
              &amp; Reset; it&apos;s off unless you turn it on, and asks you first). You sign in with your Google account,
              and mi. Notes copies your notes and folders to your Google Drive, as Markdown files in a hidden folder only mi.
              Notes can open, with the pictures and PDFs attached to them and their reminders (locked notes are never copied),
              and keeps them in step with it. Your notes then leave your device and are stored by Google,
              under Google&apos;s privacy policy. mi. Notes asks only for that hidden folder, never the rest of your Drive,
              and for your email address, to show which account it&apos;s syncing with. Turning sync off stops it; the
              copies stay in your Drive until you delete them (Google Drive&apos;s settings › Manage apps › mi. Notes ›
              Delete hidden app data).
            </p>
          </Section>

          <Section title="Permissions">
            <ul className="list-disc pl-6 space-y-2">
              <li><strong>Internet</strong>: only for the update check, the update download, the release notes and, if you turn it on, Google Drive sync, above.</li>
              <li><strong>Install apps</strong>: asked by Android the first time you install an update from inside mi. Notes.</li>
              <li><strong>Notifications, alarms and starting with the phone</strong>: only for reminders you set on notes: to show them, at their time, and to set them again after the phone restarts. Asked the first time you set a reminder.</li>
              <li><strong>Fingerprint, face or screen lock</strong>: only for App Lock and locked notes, through Android&apos;s own prompt. mi. Notes never sees your fingerprint, face or PIN, and keeps no password of its own.</li>
            </ul>
          </Section>

          <Section title="Children">
            <p>mi. Notes collects nothing from anyone, children included.</p>
          </Section>

          <Section title="Changes and contact">
            <p>
              If this policy changes, the new version will be posted on this page with a new date. Questions? Open an
              issue on <a className="text-primary hover:underline" href="https://github.com/mi-app-hub/mi-notes/issues" target="_blank" rel="noopener noreferrer">GitHub</a>.
            </p>
          </Section>
        </article>
      </div>
      <Footer />
    </main>
  );
}

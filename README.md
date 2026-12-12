# Campus Hub

Timetable, leave tracker, IR week, today's mess menu and placement mail for the PGPM 2025-27 batch at IIM Trichy, on one page.

**Live site:** https://shamikwayne007.github.io/campus-hub/

There's no login. Anyone with the link can use it, and each person's choices (subjects, groups, leaves) are saved in their own browser.

## What's in this repo

```
index.html              the whole app (served by GitHub Pages)
apps-script/
  Code.gs               the read-only data source (Google Apps Script)
  appsscript.json       its manifest: read-only scopes, web-app settings
```

## Where the data comes from

| Tab | Source |
|---|---|
| Schedule, Leaves | Live Term VI timetable feed (class-schedule-b86.pages.dev/data.json), including remarks, quizzes and cancellations |
| IR Week | Built into `index.html` from the IR week PDF |
| Food | The "MESS MENU 26-27" Google Sheet, including its cell colours |
| Placement | Mail from the 8 placement-team addresses listed in `Code.gs`, with company, role, CTC, location, eligibility and a JD summary taken from attached PDFs |

`index.html` asks the Apps Script web app (its `/exec` URL is `API_URL` in the code) for this data every few minutes.
The script runs under the owner's iimtrichy Google account, and visitors never sign in.

## Privacy and security

- The script only reads data. Its scopes are `drive.readonly`, `gmail.readonly` and `script.external_request`.
- It can return only three things: the timetable feed, the menu sheet, and mail from the 8 listed senders (plus PDFs attached to those mails).
  Every request is checked against that list, and anything else in the owner's Drive or Gmail is refused.
- There are no passwords, tokens or keys in this repo. The `/exec` URL is safe to publish, because it can only return the data above.
- The full text of mail from the 8 placement senders is visible to anyone with the link.
  If one of those senders might send something personal, remove that address from `SENDERS` in `Code.gs` and redeploy.
- Each visitor's subjects, groups and leaves are stored in their browser (localStorage) and never sent anywhere.

## Updating

- **Timetable or menu changes:** nothing to do. The app refreshes every 5 minutes.
- **Changed `Code.gs`:** paste it into the Apps Script project, then **Deploy -> Manage deployments -> Edit -> New version -> Deploy**. The URL stays the same.
- **Changed `index.html`:** commit it here. GitHub Pages republishes within a minute or two.

## Running your own copy

1. Create an Apps Script project in your Google account. Add `Code.gs`, replace the manifest with `appsscript.json`, and add an HTML file named `index` holding `index.html`.
2. Change the file IDs and `SENDERS` in `Code.gs`. Run `authorize` once to approve read-only access.
3. **Deploy -> New deployment -> Web app**, with Execute as **Me** and access set to **Anyone**. Copy the `/exec` URL.
4. Put that URL in `API_URL` in `index.html`, then publish the file with GitHub Pages (**Settings -> Pages -> Deploy from branch -> main / root**).

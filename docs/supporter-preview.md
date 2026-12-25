# Supporter Preview

Early builds for people who fund PortHub on Ko-fi. This follows the V7 plan's phase 9, which says to **start lean**: a Ko-fi page with posts for supporters, and proper preview versions. A server that checks who is a supporter
(M3-M5 in the plan) comes only once enough people use it to be worth running.

**State (2026-12-24):** PortHub's side is ready and switched off. There's no Ko-fi page yet, and no preview has been published.

## What stays true

- **Stable stays free and complete,** without an account. Security fixes never wait for a preview, and nothing that's free today moves behind support.
- **No lock.** PortHub doesn't know who supports it. A preview's link can be passed on, and the GPL allows that. Support pays for convenience and development, not for a licence.
- **Every preview's source is public** under its tag, before the build is posted.
- Support never affects owned games, saves, installed builds or ports by other people.

## In PortHub

- `-Pporthub.supportUrl=<address>` switches on Settings > *Support PortHub*: a button to the Ko-fi page, and which channel is installed. Without it the row says "Not ready yet". When the page exists, its address becomes the default in
  `app/build.gradle.kts`, and `.github/FUNDING.yml` gets it too.
- The plan's picture has "Link Ko-fi support", a lock, and an expiry date. They need the server, so they aren't there: the button opens Ko-fi, and the channel is whichever build is installed.
- A build whose version has a preview suffix says **PREVIEW** under PortHub's name. It looks for Stable releases like any other build, and is offered the first one that's newer than itself: `0.5.0-preview.2` moves to `0.5.0`, not to a
  fix for `0.4`. PortHub doesn't offer previews; those come from the posts.

## Making a preview

1. In `app/build.gradle.kts`: `versionName = "0.5.0-preview.1"`, and `versionCode` one higher than any build so far, Stable or preview. Android refuses to go back to a lower code.
2. Commit, push, and push the tag `v0.5.0-preview.1`. **Don't make a GitHub release of it**: those are public to everyone, prereleases too.
3. Build as for a release, then `python tools/check_release.py <apk>`. It checks the key, version, version code and that this exact source is on GitHub under the tag, and prints the SHA-256 for the post.
4. Post it on Ko-fi (below). The Stable release that follows needs a higher `versionCode` than every preview; the check looks at that too.

A fix for Stable while a preview is out also gets a new, higher code. People on the preview get that fix with the next preview, so make one the same day when it's a security fix.

### Text for a post

> **PortHub 0.5.0-preview.1**
>
> An early build. New things in it can break: back up your saves first.
>
> **New:** ...
> **Known problems:** ...
>
> Installs over your PortHub and keeps your sign-ins, games and settings. When 0.5.0 is out, PortHub offers it to you as usual.
>
> Download: ... (SHA-256 ...)
> Source: github.com/PepePondo/PortHub, tag v0.5.0-preview.1. Free software under the GPL-3.0.

## For the maintainer to decide

| Question | Proposal | Why |
|---|---|---|
| Price | One tier, $3 a month | The plan says $3 to $5. One tier is less to look after |
| One-time support | Thanks, and no previews | The plan's "30 days for $5 or more" would have to be tracked by hand |
| Where the APK is | Attached to the post if Ko-fi takes about 60 MB, otherwise behind a link in it | No server to run |
| When it opens | After the legal review | Taking money can change how game companies, stores and the licences of bundled parts treat PortHub |

**To read on Ko-fi first.** Its help pages can't be read automatically, so nothing here is confirmed from them:

- The [content guidelines](https://help.ko-fi.com/hc/en-us/articles/360007937553) and [copyright guidelines](https://help.ko-fi.com/hc/en-us/articles/10598202486429-Copyright-Guidelines): whether an app that sets up fan-made ports is fine.
- The [fees](https://help.ko-fi.com/hc/en-us/articles/360002506494-Does-Ko-fi-take-a-fee): search results quote 5% on memberships, plus what PayPal or Stripe take.
- Whether posts can be for one tier only, and how large an attached file may be.

## For the legal review

- Licences for noncommercial use only. Bomb Rush Cyberfunk's original Android port (PolyForm Noncommercial) isn't shipped or copied by PortHub; that has to stay so in previews.
- The terms for Unity's player, FMOD, Wwise and Steam's and GOG's services when PortHub earns money.
- PortHub lists ports by other people. Supporting PortHub must not look like paying for those ports: their own donation links stay on their pages.
- Tax and refunds, and what Ko-fi shows the maintainer about supporters.

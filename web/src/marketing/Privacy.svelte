<script lang="ts">
  import Header from './Header.svelte';
  import Footer from './Footer.svelte';
  import LegalDoc from './LegalDoc.svelte';
</script>

<div class="site-root">
  <Header current="privacy" />

  <LegalDoc
    title="Privacy Policy"
    meta="Last updated December 28, 2026 · Applies to the Evenly app and split-evenly.app"
    summary="Evenly keeps what it needs to split a bill and get you paid back. Scanned receipts are read by AI. We never sell your data or show ads."
  >
    <section class="site-doc-section">
      <span class="site-sn">01</span>
      <h2>What we collect</h2>
      <p>We collect what the app needs to split a bill and reach you about it, nothing more.</p>
      <table class="site-doc-table">
        <thead>
          <tr><th>Category</th><th>Examples</th><th>Why</th></tr>
        </thead>
        <tbody>
          <tr><td>Account</td><td>Email address, and your name if you sign in with Google or Apple</td><td>Signing you in, across devices</td></tr>
          <tr><td>Profile</td><td>Display name, payment app handles</td><td>So the group knows how to pay you</td></tr>
          <tr><td>Bill data</td><td>Expenses, items, amounts, payments</td><td>The core of splitting and settling</td></tr>
          <tr><td>Photos and files</td><td>Receipts and payment screenshots you add</td><td>Filling in the bill, and showing the group what was paid</td></tr>
          <tr><td>Usage</td><td>Features you use, what you tap, recordings without names or amounts, device type</td><td>Seeing what's confusing. Not linked to your account</td></tr>
          <tr><td>Crash reports</td><td>What the app was doing when it broke, device type</td><td>Fixing bugs</td></tr>
          <tr><td>Device</td><td>Notification token</td><td>Sending you notifications</td></tr>
          <tr><td>Feedback</td><td>What you write to us, and your name and email if you give them</td><td>Reading it and replying</td></tr>
        </tbody>
      </table>
      <p>We never request payment credentials, bank details, or card numbers. Settling up happens in whatever payment app you already use.</p>
    </section>

    <section class="site-doc-section">
      <span class="site-sn">02</span>
      <h2>How we use it</h2>
      <p>
        To run the core features: splitting, balances, and notifying you when someone adds an expense
        or claims an item.
      </p>
      <p>
        <strong>Reading receipts with AI.</strong> We ask before the first one. If you allow it, we send each
        receipt you scan to
        Claude AI, made by Anthropic, which reads the items, prices and total. Anything printed on the receipt
        goes with it, such as a name or the last digits of a card. Anthropic may not train its AI on
        it, and normally deletes it within 30 days, unless the law or its safety rules require longer.
      </p>
      <p>
        <strong>Seeing how Evenly is used.</strong> We use PostHog to see which features people use and
        where they get stuck. This data carries a random ID, not your name, email or account, and we
        don't try to work out whose it is. It includes recordings of how people move through Evenly.
        Names, amounts, photos and anything you type are left out of them. PostHog receives your
        internet address when data arrives and is set to throw it away. We don't use it to work out where you are. In the EU, the EEA and Canada the app asks first.
      </p>
      <div class="site-doc-note"><b>No ads.</b> We don't show ads, collect an advertising ID, or use your data to target you.</div>
    </section>

    <section class="site-doc-section">
      <span class="site-sn">03</span>
      <h2>The web claim link</h2>
      <p>A payer can send a bill as a link that opens in any browser, no account required. It only ever handles the one bill it was sent for:</p>
      <ul>
        <li>The link stays available until a group member turns it off or the bill is deleted.</li>
        <li>The person opening it types just a first name to say which items they had.</li>
        <li>Claims are saved to the bill so the group can see the split.</li>
        <li>The browser remembers who you said you are, so you don't have to pick your name again.</li>
        <li>PostHog measures how these pages are used, as described above. It never gets the private part of a link.</li>
      </ul>
    </section>

    <section class="site-doc-section">
      <span class="site-sn">04</span>
      <h2>Who we share it with</h2>
      <p>These companies help run Evenly. Each gets only what it needs for the job listed:</p>
      <ul>
        <li><strong>Supabase</strong>, stores your account, groups, bills and photos.</li>
        <li><strong>Anthropic</strong>, whose Claude AI reads the receipts you scan.</li>
        <li><strong>PostHog</strong>, usage data and recordings, stored in the United States.</li>
        <li><strong>Google (Firebase)</strong>, crash reports and notifications.</li>
        <li><strong>Apple and Google</strong>, sign-in if you choose it, and delivering notifications.</li>
        <li><strong>Resend</strong>, sends our emails.</li>
        <li><strong>Slack</strong>, alerts us when you send feedback, including what you wrote.</li>
        <li><strong>Vercel</strong>, hosts split-evenly.app.</li>
      </ul>
      <p>
        <strong>Your group</strong> can see your name, payment handles, bills, and the photos you add.
        Anyone with a bill link can see that bill. Photos are stored at long, hard-to-guess web
        addresses, and anyone who has a photo's exact address can open it.
      </p>
      <p>We do not sell personal information, or share it with data brokers or advertisers.</p>
    </section>

    <section class="site-doc-section">
      <span class="site-sn">05</span>
      <h2>Retention &amp; deletion</h2>
      <p>
        We keep account and bill data while your account is active. You can delete your account from
        Profile. After 30 days, in which you can change your mind, we remove your email, name and
        payment handles and end your sign-in. Bills you shared stay with the group, under the name
        "Deleted user", so everyone else's balances still add up.
      </p>
      <p>
        Recordings are deleted after 30 days. We keep other usage data for as long as it helps us
        improve Evenly.
      </p>
    </section>

    <section class="site-doc-section">
      <span class="site-sn">06</span>
      <h2>Your choices</h2>
      <ul>
        <li><strong>Turn off usage analytics</strong> any time in Settings → Privacy. This stops PostHog, including recordings, in the app. It doesn't stop crash reports.</li>
        <li><strong>Turn off AI reading</strong> any time in Settings → Privacy, or on the website's add-expense page. You can still add photos in the app and type any expense in yourself, and nothing goes to Claude AI.</li>
        <li><strong>Export a group</strong> as a spreadsheet from its settings.</li>
        <li><strong>Delete your account</strong> from Profile.</li>
        <li><strong>Choose your notifications</strong> in Profile, or turn them off in your phone's settings.</li>
        <li><strong>On the website</strong>, there's no switch for usage analytics yet.</li>
      </ul>
      <p>Depending on where you live, you may have additional rights to access, correct, or port your data. Reach us below to exercise them.</p>
    </section>

    <section class="site-doc-section">
      <span class="site-sn">07</span>
      <h2>Children's privacy</h2>
      <p>Evenly isn't directed at children under 13, and we don't knowingly collect their information. If you believe a child has an account, contact us and we'll remove it.</p>
    </section>

    <section class="site-doc-section">
      <span class="site-sn">08</span>
      <h2>Changes to this policy</h2>
      <p>If we make a material change to how we handle your data, we'll notify you in the app before it takes effect. The date above always reflects the latest version.</p>
    </section>

    <section class="site-doc-section">
      <span class="site-sn">09</span>
      <h2>Contact</h2>
      <p>Reach the Evenly team at <a href="mailto:tech.octagontechnologies@gmail.com">tech.octagontechnologies@gmail.com</a>.</p>
    </section>
  </LegalDoc>

  <Footer />
</div>

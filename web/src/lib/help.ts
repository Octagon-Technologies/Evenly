/**
 * The help center's articles, in one table: the pages under `/help`, their `seo.ts` rows, their
 * JSON-LD and the sitemap check in `test/help.test.ts` all read from here.
 *
 * Every on-screen label in `**bold**` is copied from the Kotlin UI copy in
 * `code/shared/src/commonMain/kotlin/app/splitevenly/ui/`, never paraphrased: a reader (or an AI
 * overview quoting this page) taps exactly what the page names. Each article says which files it was
 * read from. When one of those screens changes its wording, the article changes with it.
 *
 * Titles are the question the way people type it into a search box, and the first thing under the
 * title is a one-sentence answer, because that sentence is what a search result quotes.
 */

/** Markup inside step and note text: `**Label**` renders bold, `[text](/path)` renders a link. */
export type RichText = string;

export type HelpSection = {
  /** Omitted for an article that is a single list of steps. */
  heading?: string;
  steps: RichText[];
};

export type HelpNote = { heading: string; body: RichText[] };

export type HelpArticle = {
  slug: string;
  /** The H1 and the JSON-LD name: the question as someone would search it. */
  question: string;
  /** Short form for the `<title>` tag, before " · Evenly Help". */
  short: string;
  /** One sentence. Shown first on the page, used as the meta description and the FAQ answer. */
  answer: string;
  sections: HelpSection[];
  notes?: HelpNote[];
};

export const HELP_UPDATED = 'November 2026';

export const ARTICLES: HelpArticle[] = [
  // Read from: screen/group/GroupHomeScreen.kt, components/EvButton.kt (EvFab), screen/expense/SplitApproachChooser.kt,
  // AddExpenseScreen.kt, AddExpenseHeader.kt, DivideSplitBody.kt, SplitLogic.kt (segment labels Even/Share/%/Exact).
  // TODO(feedback-nov): the unified Add expense screen replaces the "How are you splitting this?" chooser.
  // Rewrite steps 2-3 when it lands; today the uneven modes sit behind the card titled "Split evenly".
  {
    slug: 'split-an-expense-unevenly',
    question: 'How do I split an expense unevenly in Evenly?',
    short: 'Split an expense unevenly',
    answer:
      'Tap Add expense in the group, choose Split evenly, then under How to split tap %, Share or Exact and set each person\'s part before you save.',
    sections: [
      {
        steps: [
          'Open the group. You land on the **Expenses** tab.',
          'Tap **Add expense**.',
          'On **How are you splitting this?**, tap **Split evenly**. Despite the name, this opens the **Split one amount** editor, which also does uneven splits.',
          'Type what it was for under **What was it for?** and enter the total amount.',
          'Check **Paid by**, and tick everyone sharing the cost under **Who\'s splitting this?**.',
          'Under **How to split**, tap **%** (percentage), **Share** (shares) or **Exact** (exact amounts), and fill in each person as described below.',
          'Tap **Save expense**.',
        ],
      },
    ],
    notes: [
      {
        heading: 'Split by percentage (%)',
        body: [
          'Type a percentage next to each name. The line under the list counts down, for example **20% left to assign**, until it reads **All assigned**. Tap **Distribute remainder** to share out whatever is left.',
        ],
      },
      {
        heading: 'Split by shares (Share)',
        body: [
          'Use the plus and minus next to each name to set how many shares they take. Someone with 2 shares pays twice as much as someone with 1, which suits a couple paying for two or someone who stayed an extra night.',
        ],
      },
      {
        heading: 'Split by exact amounts (Exact)',
        body: [
          'Type the amount each person owes. The line under the list shows what is still unassigned, for example **$12.00 left to assign**, until it reads **All assigned**.',
        ],
      },
      {
        heading: 'Splitting a restaurant bill?',
        body: [
          'If each person should pay for what they ordered, split it by item instead. See [How do I split a restaurant bill by item?](/help/split-a-restaurant-bill-by-item).',
        ],
      },
    ],
  },

  // Read from: screen/expense/SplitApproachChooser.kt, bill/ItemizedExpenseBody.kt (scan hero), bill/ReceiptReviewScreen.kt,
  // bill/BillAssignScreen.kt, bill/BillAssignCard.kt, bill/BillReviewScreen.kt, expense/RestaurantSplitPrompt.kt,
  // home/HomeScreen.kt + quick/QuickSplitNamesScreen.kt (one-time bill).
  // TODO(feedback-nov): the unified Add expense screen folds "Split by items" into the same editor; update steps 1-2.
  {
    slug: 'split-a-restaurant-bill-by-item',
    question: 'How do I split a restaurant bill by item?',
    short: 'Split a restaurant bill by item',
    answer:
      'Add the expense with Split by items, scan the receipt, then tap who had each item, either on your phone or by sharing a link so everyone picks their own.',
    sections: [
      {
        steps: [
          'Open the group and tap **Add expense**.',
          'Tap **Split by items** ("Good for restaurant bills").',
          'Tap **Scan the receipt** and choose **Camera**, **Photos** or **File or PDF**. Several pages count as one bill.',
          'On **Review the receipt**, check the items and prices. Tap an item to fix it, tap **Add missing item** for anything the scan missed, and check **Tax and tip**.',
          'Tap **Assign items** to assign everything on your phone, or **Share link** to let everyone pick what they had from their own phone.',
          'On **Assign the items**, tap the people who had each item. For a shared dish, tap everyone who shared it and the price is split between them.',
          'Tap **Review assignments**, check who owes what, then tap **Finish splitting**.',
        ],
      },
    ],
    notes: [
      {
        heading: 'No receipt to scan?',
        body: ['Type the items yourself with **Add item** instead of scanning.'],
      },
      {
        heading: 'Not in a group?',
        body: [
          'On the home screen, tap **New**, then **Split a one-time bill**. Type each person\'s name under **Who\'s splitting?**, tap **Next: add the bill**, and carry on from step 2. No group is needed.',
        ],
      },
      {
        heading: 'Let everyone pick their own items',
        body: [
          'Open the expense and tap **Let friends pick their items**. Friends scan the QR code or open the link in their browser and tap what they had. They do not need the app. See [How do I share a group or a bill with someone who doesn\'t have Evenly?](/help/share-with-someone-without-the-app).',
        ],
      },
    ],
  },

  // Read from: screen/group/GroupMembers.kt ("Add"/"Add people"), group/MembersSheet.kt, expense/BillPickCard.kt,
  // expense/ExpenseDetailScreen.kt ("Share the link"), bill/BillShareLinkScreen.kt, home/HomeScreen.kt,
  // quick/QuickSplitNamesScreen.kt, and web/src/screens/join/ for what the friend sees.
  {
    slug: 'share-with-someone-without-the-app',
    question: 'How do I share a group or a bill with someone who doesn\'t have Evenly?',
    short: 'Share with someone who doesn\'t have the app',
    answer:
      'Send them the group\'s invite link (or one bill\'s link), which they open in any browser to pick their name and see what they owe, with no app or account needed.',
    sections: [
      {
        heading: 'Share a whole group',
        steps: [
          'Open the group. On the **Expenses** tab, tap **Add** next to the members at the top (it says **Add people** if you are the only one in the group).',
          'Tap **Share invite link** and send it by text or chat. If they are next to you, tap **Show QR code** and let them scan it.',
          'Your friend opens the link in their browser and answers **Are any of these you?**, or types the name the group should call them.',
          'They can now see the group\'s expenses and balances, add an expense and settle up, all in the browser.',
        ],
      },
      {
        heading: 'Share one bill',
        steps: [
          'Open the expense.',
          'Tap **Let friends pick their items** for a bill split by item, or **Share the link** for a one-time split.',
          'Tap **Share the link** and send it, or let friends scan the QR code on your screen.',
          'Friends open the bill in their browser and tap their name to pick their items or see their share.',
        ],
      },
    ],
    notes: [
      {
        heading: 'Splitting one bill with people outside any group',
        body: [
          'On the home screen, tap **New**, then **Split a one-time bill**. Type each person\'s name, tap **Next: add the bill**, save it, and share it as above.',
        ],
      },
      {
        heading: 'Group link or bill link?',
        body: [
          'The invite link adds someone to the whole group. A bill\'s link only covers that one bill. To split just one bill, share the bill\'s link.',
        ],
      },
    ],
  },

  // Read from: screen/expense/ExpenseDetailScreen.kt + BillPaymentSheets.kt (BalanceChip, RecordPaymentSheet),
  // people/PersonScreen.kt + people/RecordPaymentSheet.kt.
  {
    slug: 'record-a-payment',
    question: 'How do I record a payment in Evenly?',
    short: 'Record a payment',
    answer:
      'Open the expense, tap the amount left on the person\'s row (for example "$24.00 left"), check the amount and tap Record payment.',
    sections: [
      {
        steps: [
          'Open the group and tap the expense that was paid back.',
          'Find the person who paid and tap the blue amount on their row, for example **$24.00 left ›**.',
          'The sheet is titled with who paid whom, such as "Kevin paid you". The amount starts at everything they still owe; change it if they paid part of it.',
          'Tap **Via** to choose how they paid (Venmo, Cash, Zelle and others), and set the date if it was not today.',
          'Tap **Record payment**. Once they have paid in full, their row shows **✓ Paid**.',
        ],
      },
    ],
    notes: [
      {
        heading: 'Record a payment against a person instead of one bill',
        body: [
          'Open the **People** tab, tap the person who owes you, tap **Record payment**, enter the amount and tap **Save payment**. Evenly applies it to their oldest expenses first.',
        ],
      },
      {
        heading: 'Paying off several expenses at once',
        body: ['See [How do I settle up with someone in Evenly?](/help/settle-up).'],
      },
    ],
  },

  // Read from: screen/expense/BillPaymentSheets.kt (History, EditBillPaymentSheet),
  // settle/SettlePersonScreen.kt + settle/PaymentSheets.kt (PaymentActionSheet, PaymentEditSheet).
  {
    slug: 'change-or-remove-a-payment',
    question: 'How do I change or remove a payment in Evenly?',
    short: 'Change or remove a payment',
    answer:
      'Open the expense, tap the person\'s amount chip, tap Edit next to the payment under History, then change it and tap Save, or tap Cancel payment twice to remove it.',
    sections: [
      {
        heading: 'From the expense',
        steps: [
          'Open the group and tap the expense.',
          'Tap the amount chip on the person\'s row, for example **$24.00 left ›** or **✓ Paid ›**.',
          'Under **History**, tap **Edit** next to the payment.',
          'Change the amount, how it was paid or the date, then tap **Save**.',
          'To remove the payment instead, tap **Cancel payment**, then **Tap again to cancel this payment**. That amount goes back to being owed.',
        ],
      },
      {
        heading: 'From a settle-up payment',
        steps: [
          'Open the group, tap **Balances**, tap the person, then tap **Settle up with** and their name.',
          'Under **Payments**, tap the payment.',
          'Tap **Change amount** to fix the amount, then **Save**.',
          'To remove it, tap **I didn\'t pay this** (or **I didn\'t get this**), then tap the button again, now reading **Remove this $24.00 payment** (with your amount), to confirm.',
        ],
      },
    ],
  },

  // Read from: screen/settle/PaymentProofViews.kt (PaymentProofTile, PaymentProofThumb), settle/SettlePersonScreen.kt,
  // settle/SettleSingleSheet.kt, expense/BillPaymentSheets.kt (History thumbnails), docs/features/payment-proof.md.
  {
    slug: 'add-a-payment-screenshot',
    question: 'How do I add a screenshot of a payment in Evenly?',
    short: 'Add a payment screenshot',
    answer:
      'When you settle up, tap Add a screenshot before you mark it paid; for a payment already recorded, tap the plus next to it under History on the expense.',
    sections: [
      {
        heading: 'While you settle up',
        steps: [
          'Open the group, tap **Balances**, tap the person you paid, then tap **Settle up with** and their name.',
          'Tick the expenses you paid off.',
          'Tap **Add a screenshot** and pick the screenshot from your photos.',
          'Tap **Mark as paid**, or pay with your payment app and confirm with **Yes, mark paid**.',
        ],
      },
      {
        heading: 'For a payment you already recorded',
        steps: [
          'Open the expense and tap the amount chip on the person\'s row.',
          'Under **History**, tap the plus next to the payment and pick the screenshot.',
        ],
      },
    ],
    notes: [
      {
        heading: 'Who sees it?',
        body: [
          'The other person in the payment is told a screenshot was added and can open it from the bill. It uploads in the background, so you can close the app. A screenshot is optional and is never needed to record a payment.',
        ],
      },
    ],
  },

  // Read from: screen/group/IdentityClaimCard.kt, group/IdentityChecklist.kt, home/JoinGroupSheet.kt, group/MembersSheet.kt.
  // TODO(feedback-nov): W9 ("I signed up. Where are my books?") may add one link covering every group and
  // one-time split. Rewrite this article when it lands; until then the group link is the only way in.
  {
    slug: 'get-old-expenses-after-signing-up',
    question: 'I just signed up for Evenly. How do I get my old expenses?',
    short: 'Get your old expenses after signing up',
    answer:
      'Open the group\'s invite link on your phone, join the group, and answer "Is this you?" by picking the name your friends added you under; its expenses then move to your account.',
    sections: [
      {
        steps: [
          'Ask someone in the group to send you the group\'s invite link. They find it under **Add** next to the members, then **Share invite link**.',
          'Open the link on your phone, signed in to Evenly, and tap **Join group**.',
          'Evenly asks **Are any of these you?** (or **Is this you?** when there is one name). Each name shows what it adds to what you owe. Tick the name you were added under, even if it is a nickname or spelled differently.',
          'Tap **Confirm** with your name, then **Yes, that\'s me**. Those expenses move to your account and everyone\'s balances update.',
          'Do the same with each group you were in.',
        ],
      },
    ],
    notes: [
      {
        heading: 'Already joined the group?',
        body: [
          'The same question appears as a card at the top of the group\'s **Expenses** tab. Tick your name and tap **Confirm** with your name.',
        ],
      },
      {
        heading: 'Careful with "None of these are me"',
        body: [
          'Tap it only if none of the names is you. Evenly will not ask about those names again.',
        ],
      },
      {
        heading: 'One-time splits',
        body: [
          'A one-time split someone shared with you before you signed up cannot be moved to your account yet. You can still open its link to see your share.',
        ],
      },
    ],
  },

  // Read from: screen/group/GroupHomeScreen.kt (tab labels), group/GroupBalancesTab.kt, settle/SettlePersonScreen.kt.
  {
    slug: 'settle-up',
    question: 'How do I settle up with someone in Evenly?',
    short: 'Settle up with someone',
    answer:
      'Open the group\'s Balances tab, tap the person you owe, tap Settle up with their name, tick what you are paying off, then pay with your payment app or tap Mark as paid.',
    sections: [
      {
        steps: [
          'Open the group and tap **Balances** at the bottom.',
          'Under **You owe**, tap the person to see the expenses behind the amount.',
          'Tap **Settle up with** and their name.',
          'Tick the expenses you are paying off. All of them start ticked. To pay part of it, change the amount under **You\'re paying**.',
          'Tap **Pay with** their payment app (for example **Pay $40.00 with Venmo**). Evenly opens the app; once the payment goes through, come back and tap **Yes, mark paid**.',
          'Paid another way, such as cash? Tap **Mark as paid** instead.',
        ],
      },
    ],
    notes: [
      {
        heading: 'Evenly does not move money',
        body: [
          'Evenly keeps track of who owes what. The money itself goes through whatever you already use, and Evenly records that it was paid.',
        ],
      },
      {
        heading: 'Someone paid you back?',
        body: ['Record it on the expense. See [How do I record a payment in Evenly?](/help/record-a-payment).'],
      },
    ],
  },
];

export function articleBySlug(slug: string): HelpArticle | undefined {
  return ARTICLES.find((a) => a.slug === slug);
}

/** `RichText` with its markup removed, for JSON-LD and meta tags, which take plain text. */
export function plain(text: RichText): string {
  return text.replace(/\*\*([^*]+)\*\*/g, '$1').replace(/\[([^\]]+)\]\([^)]+\)/g, '$1');
}

/** Splits `RichText` into runs a template can render without `{@html}`. */
export function richParts(text: RichText): ({ kind: 'text' | 'bold'; text: string } | { kind: 'link'; text: string; href: string })[] {
  const parts: ReturnType<typeof richParts> = [];
  const re = /\*\*([^*]+)\*\*|\[([^\]]+)\]\(([^)]+)\)/g;
  let last = 0;
  for (let m = re.exec(text); m; m = re.exec(text)) {
    if (m.index > last) parts.push({ kind: 'text', text: text.slice(last, m.index) });
    if (m[1] !== undefined) parts.push({ kind: 'bold', text: m[1] });
    else parts.push({ kind: 'link', text: m[2], href: m[3] });
    last = re.lastIndex;
  }
  if (last < text.length) parts.push({ kind: 'text', text: text.slice(last) });
  return parts;
}

export const helpPath = (slug: string) => `/help/${slug}`;

/** schema.org `HowTo` for one article. Sections become `HowToSection`s only when there is more than one. */
export function howToJsonLd(article: HelpArticle, origin: string): object {
  const url = `${origin}${helpPath(article.slug)}`;
  const step = (text: RichText, i: number, prefix: string) => ({
    '@type': 'HowToStep',
    position: i + 1,
    url: `${url}#${prefix}${i + 1}`,
    text: plain(text),
  });
  const single = article.sections.length === 1;
  return {
    '@context': 'https://schema.org',
    '@type': 'HowTo',
    name: article.question,
    description: article.answer,
    url,
    inLanguage: 'en',
    step: single
      ? article.sections[0].steps.map((s, i) => step(s, i, 'step-'))
      : article.sections.map((sec, si) => ({
          '@type': 'HowToSection',
          name: sec.heading,
          position: si + 1,
          itemListElement: sec.steps.map((s, i) => step(s, i, `s${si + 1}-step-`)),
        })),
  };
}

/** schema.org `FAQPage` for the index: each article's question, answered by its first sentence. */
export function faqJsonLd(origin: string): object {
  return {
    '@context': 'https://schema.org',
    '@type': 'FAQPage',
    url: `${origin}/help`,
    mainEntity: ARTICLES.map((a) => ({
      '@type': 'Question',
      name: a.question,
      acceptedAnswer: {
        '@type': 'Answer',
        text: a.answer,
        url: `${origin}${helpPath(a.slug)}`,
      },
    })),
  };
}

/** JSON for an inline `<script type="application/ld+json">`: `<` escaped so no string can close the tag. */
export function jsonLdScript(data: object): string {
  return `<script type="application/ld+json">${JSON.stringify(data).replace(/</g, '\\u003c')}</script>`;
}

import { PROOF_AUDIENCE } from './proofAudience.ts';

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

/** Shown on every page and sent as `dateModified`: answer engines favour pages that say when they were checked. */
export const HELP_UPDATED = 'December 2026';
export const HELP_UPDATED_ISO = '2026-12-13';

export const ARTICLES: HelpArticle[] = [
  // Read from: screen/expense/AddExpenseScreen.kt + SplitModeTiles.kt + AddExpenseReceiptCard.kt,
  // bill/ItemizedExpenseBody.kt, bill/BillChooserScreen.kt, bill/BillAssignScreen.kt, bill/BillReviewScreen.kt,
  // bill/BillShareLinkScreen.kt, home/HomeScreen.kt, quick/QuickSplitNamesScreen.kt.
  {
    slug: 'split-a-restaurant-bill-by-item',
    question: 'How do I split a restaurant bill by item?',
    short: 'Split a restaurant bill by item',
    answer:
      'In Evenly, tap Add expense, choose By items, scan the receipt, then assign each item on your phone or share a link so everyone picks what they had.',
    sections: [
      {
        steps: [
          'Open the group and tap **Add expense**.',
          'Under **How to split**, choose **By items**.',
          'On the receipt card, tap **Camera**, **Photos** or **File**. Evenly reads the items, tax and tip.',
          'Check the items. Add anything missing with **Add an item by hand**, then tap **Save & continue**.',
          'Tap **Assign on this phone**, or **Share link or QR code** so friends pick their own items.',
          'On **Assign the items**, tap who had each item. Tap several people for a shared dish.',
          'Tap **Finish**.',
        ],
      },
    ],
    notes: [
      {
        heading: 'Not in a group?',
        body: [
          'On the home screen, tap **New**, then **Split a one-time bill**. Add names under **Who\'s splitting?**, tap **Next: add the bill**, and continue from step 2.',
        ],
      },
      {
        heading: 'Do friends need the app?',
        body: [
          'No. They open the link in any browser and tap what they had. See [Someone sent me an Evenly link. Do I need the app?](/help/open-a-link-without-the-app).',
        ],
      },
    ],
  },

  // Read from: screen/expense/SplitModeTiles.kt, expense/DivideSplitBody.kt, expense/AddExpenseHeader.kt.
  {
    slug: 'split-an-expense-unevenly',
    question: 'How do I split an expense unevenly in Evenly?',
    short: 'Split an expense unevenly',
    answer:
      'Tap Add expense, choose Percentage under How to split, type each person\'s whole-number percentage until it reads Adds up to 100%, and tap Save.',
    sections: [
      {
        steps: [
          'Open the group and tap **Add expense**.',
          'Enter the amount and what it was for, and check **Paid by**.',
          'Under **How to split**, choose **Percentage**.',
          'Type a whole-number percentage next to each name. The line below counts down, for example **20% left to assign**.',
          'When it reads **Adds up to 100%**, tap **Save**.',
        ],
      },
    ],
    notes: [
      {
        heading: 'Each person paying for what they ordered?',
        body: ['Use **By items** instead. See [How do I split a restaurant bill by item?](/help/split-a-restaurant-bill-by-item).'],
      },
      {
        heading: 'Older expenses',
        body: ['An expense saved with Share or Exact, or with decimal percentages, still opens as it was saved.'],
      },
    ],
  },

  // Read from: screen/expense/AddExpenseReceiptCard.kt (card, sources, Replace), bill/ItemizedExpenseBody.kt.
  {
    slug: 'scan-a-receipt',
    question: 'How do I scan a receipt in Evenly?',
    short: 'Scan a receipt',
    answer:
      'Tap Add expense, then Camera, Photos or File on the Scan a receipt card, and Evenly fills in the title, total and, with By items, every item, tax and tip.',
    sections: [
      {
        steps: [
          'Open the group and tap **Add expense**.',
          'To split by item, choose **By items** under **How to split** first.',
          'On the **Scan a receipt** card, tap **Camera** to take a photo, **Photos** to pick one, or **File** for a PDF.',
          'Wait a few seconds while the card reads it. Check the result and fix anything it got wrong.',
        ],
      },
    ],
    notes: [
      {
        heading: 'Wrong receipt?',
        body: ['Tap **Replace** on the card and pick another one. Evenly reads it again. To take it off, tap **Remove**.'],
      },
      {
        heading: 'Don\'t want AI to read it?',
        body: ['The first time, Evenly asks before sending a receipt to Claude AI. Tap **Add photo without AI** to attach the photo and type the bill in yourself. Change your answer any time in Settings, under **Privacy**.'],
      },
      {
        heading: 'Long receipt?',
        body: ['Add each page. Several pages count as one bill.'],
      },
    ],
  },

  // Read from: screen/group/GroupMembers.kt, group/MembersSheet.kt, expense/BillPickCard.kt,
  // expense/ExpenseDetailScreen.kt ("Share the link"), bill/BillShareLinkScreen.kt, and web/src/screens/join/.
  {
    slug: 'share-with-someone-without-the-app',
    question: 'How do I share a group or a bill with someone who doesn\'t have Evenly?',
    short: 'Share with someone who doesn\'t have the app',
    answer:
      'Send them the group\'s invite link or a bill\'s link; they open it in any browser, tap their name, and see or pay what they owe with no app or account.',
    sections: [
      {
        heading: 'Share a group',
        steps: [
          'Open the group and tap **Add** next to the members (or **Add people**).',
          'Tap **Share invite link** and send it, or tap **Show QR code** for someone next to you.',
          'They open it, tap their name under **Who are you?**, and see the group in their browser.',
        ],
      },
      {
        heading: 'Share one bill',
        steps: [
          'Open the expense.',
          'For a bill split by item, tap the share icon at the top, beside **Edit**. For an even one-time split, tap **Share the link**.',
          'Tap **Share the link** and send it, or let friends scan the QR code.',
        ],
      },
    ],
    notes: [
      {
        heading: 'Bill in a group',
        body: [
          'A group bill shares the group\'s link. Friends tap their name and pick the bill under **Needs your pick**.',
        ],
      },
    ],
  },

  // Read from: web/src/components/NamePicker.svelte + WhoHeader.svelte, screens/ClaimList.svelte,
  // screens/Summary.svelte, screens/PaySheet.svelte, screens/join/JoinName.svelte, screens/group/GroupPage.svelte.
  {
    slug: 'open-a-link-without-the-app',
    question: 'Someone sent me an Evenly link. Do I need the app?',
    short: 'Open an Evenly link without the app',
    answer:
      'No, you open an Evenly link in any phone browser, tap your name, pick what you had, and pay your share without downloading anything or making an account.',
    sections: [
      {
        steps: [
          'Open the link. Under **Who are you?**, tap your name. Not there? Tap **Not on the list** and type it.',
          'If you see **Welcome back**, tap **Pick your items** to get started. You can also check your total with **See what you owe**.',
          'Tap each item you had. For a shared dish, tap everyone under **Who shared this?**.',
          'Tap **I\'m done**. In a group you land on **Balances**, which counts everything between you and each person. On a one-time split you see **What you had** and your total.',
          'If you owe money, tap **Settle up with** and their name in a group, or **Pay** and their name on a one-time split. Choose **All of it** or **Part of it**, pay them, and record it.',
        ],
      },
    ],
    notes: [
      {
        heading: 'Got a group link?',
        body: [
          'You see the whole group: its expenses, your balances, **Add expense** and settle up. Itemized bills waiting for you are under **Needs your pick**.',
        ],
      },
      {
        heading: 'Paid in cash?',
        body: ['In the pay sheet, tap **Mark as paid** instead.'],
      },
    ],
  },

  // Read from: screen/group/MembersSheet.kt ("Add people", "Add by name", "Add new member"), group/GroupMembers.kt.
  {
    slug: 'add-people-to-a-group',
    question: 'How do I add someone to a group in Evenly?',
    short: 'Add people to a group',
    answer:
      'Open the group, tap Add next to the members, then share the invite link, show the QR code, or tap Add by name to add someone who is not on Evenly yet.',
    sections: [
      {
        steps: [
          'Open the group and tap **Add** next to the members at the top.',
          'Tap **Share invite link** to send it by text, or **Show QR code** for someone next to you.',
          'Or tap **Add by name**, type their name, and tap **Add**. You can split with them right away.',
        ],
      },
    ],
    notes: [
      {
        heading: 'Same name twice?',
        body: [
          'A group cannot have two people with the same name. Add a last name or initial, for example "Sam K".',
        ],
      },
      {
        heading: 'Added by name, then they sign up?',
        body: [
          'They claim the name and its expenses. See [I just signed up for Evenly. How do I get my old expenses?](/help/get-old-expenses-after-signing-up).',
        ],
      },
    ],
  },

  // Read from: screen/group/GroupHomeScreen.kt (tabs), people/PersonScreen.kt ("Pay <name>"),
  // settle/SettlePersonScreen.kt, settle/DeepLinkConfirmSheet.kt.
  {
    slug: 'settle-up',
    question: 'How do I settle up with someone in Evenly?',
    short: 'Settle up with someone',
    answer:
      'Open the group\'s Balances tab, tap the person, tap Pay and their name, tick the expenses you are paying off, then pay with their payment app or tap Mark as paid.',
    sections: [
      {
        steps: [
          'Open the group and tap **Balances** at the bottom.',
          'Tap the person you owe, then tap **Pay** and their name.',
          'Tick the expenses you are paying off. To pay part, change the amount under **You\'re paying**.',
          'Tap **Pay** with their app (for example **Pay $40.00 with Venmo**). Pay, come back, and tap **Yes, I paid** when asked **Did the payment go through?**.',
          'Paid in cash or another way? Tap **Mark as paid**.',
        ],
      },
    ],
    notes: [
      {
        heading: 'Evenly does not move money',
        body: ['Evenly tracks who owes what. You pay through the app you already use, and Evenly records it.'],
      },
      {
        heading: 'Want friends to pay you in one tap?',
        body: ['See [How do I add my Venmo, Cash App, PayPal or Zelle to Evenly?](/help/add-your-payment-app).'],
      },
    ],
  },

  // Read from: screen/expense/ExpenseDetailScreen.kt + BillPaymentSheets.kt, people/PersonScreen.kt + RecordPaymentSheet.kt.
  {
    slug: 'record-a-payment',
    question: 'How do I record a payment in Evenly?',
    short: 'Record a payment',
    answer:
      'Open the expense, tap the blue amount on the person\'s row (for example "$24.00 left"), check the amount, choose how they paid, and tap Record payment.',
    sections: [
      {
        steps: [
          'Open the expense that was paid back.',
          'Tap the blue amount on the person\'s row, for example **$24.00 left ›**.',
          'Change the amount if they paid only part.',
          'Tap **Via** to pick how they paid (Venmo, Cash, Zelle and others) and **On** to change the date.',
          'Tap **Record payment**. Paid in full shows **✓ Paid**.',
        ],
      },
    ],
    notes: [
      {
        heading: 'Paid back for several expenses at once?',
        body: [
          'Open **Balances**, tap the person, and tap **Record payment**. Tick the expenses it covers and record it there.',
        ],
      },
    ],
  },

  // Read from: screen/expense/BillPaymentSheets.kt (History, "Change", edit sheet), people/PaymentsScreen.kt.
  {
    slug: 'change-or-remove-a-payment',
    question: 'How do I change or remove a payment in Evenly?',
    short: 'Change or remove a payment',
    answer:
      'Open the expense, tap the person\'s amount, tap Change next to the payment under History, then edit it and tap Save, or tap Cancel payment twice to remove it.',
    sections: [
      {
        steps: [
          'Open the expense and tap the amount on the person\'s row, for example **✓ Paid ›**.',
          'Under **History**, tap **Change** next to the payment.',
          'Edit the amount, method or date, then tap **Save**.',
          'To remove it, tap **Cancel payment**, then **Tap again to cancel this payment**. The amount is owed again.',
        ],
      },
    ],
    notes: [
      {
        heading: 'Can\'t find the expense?',
        body: ['On the **People** tab, tap **Payments**. It lists every payment you made or received, each with **Change**.'],
      },
    ],
  },

  // Read from: screen/settle/PaymentProofViews.kt, settle/PaymentSheets.kt, expense/BillPaymentSheets.kt (History "+").
  {
    slug: 'add-a-payment-screenshot',
    question: 'How do I add a screenshot of a payment in Evenly?',
    short: 'Add a payment screenshot',
    answer:
      'Tap Add a screenshot on the payment sheet, or, for a payment already recorded, tap the plus next to it under History on the expense, and pick the screenshot.',
    sections: [
      {
        steps: [
          'Open the expense and tap the amount on the person\'s row.',
          'Under **History**, tap the plus next to the payment.',
          'Pick the screenshot from your photos.',
        ],
      },
    ],
    notes: [
      {
        heading: 'Who sees it?',
        body: [
          PROOF_AUDIENCE,
          'It is optional and uploads in the background.',
        ],
      },
    ],
  },

  // Read from: screen/settings/ProfileScreen.kt ("Payment apps"), settings/PaymentHandlesScreen.kt,
  // expense/PaymentHandleAskSheet.kt ("Let them pay you in one tap").
  {
    slug: 'add-your-payment-app',
    question: 'How do I add my Venmo, Cash App, PayPal or Zelle to Evenly?',
    short: 'Add your payment app',
    answer:
      'Tap your picture at the top of the home screen, tap Payment apps, and add your Venmo, Cash App, PayPal or Zelle so friends who owe you can pay you in one tap.',
    sections: [
      {
        steps: [
          'Tap your picture at the top of the home screen, then **Payment apps**.',
          'Pick the app and type your username, or your email or phone number for Zelle.',
          'Save it. When friends settle up, Evenly opens that app with your name and the amount filled in.',
        ],
      },
    ],
    notes: [
      {
        heading: 'Asked after you paid for something?',
        body: [
          'After you add an expense you paid, Evenly may show **Let them pay you in one tap**. Add your app there, or tap **Not now**.',
        ],
      },
      {
        heading: 'Zelle',
        body: ['Zelle has no link to open, so friends get your email or number copied instead.'],
      },
    ],
  },

  // Read from: navigation/MainShell.kt (Groups / People tabs), people/PeopleListScreen.kt, people/PeopleScopeBar.kt,
  // people/PersonScreen.kt, people/PaymentsScreen.kt.
  {
    slug: 'see-what-you-owe-across-groups',
    question: 'How do I see what I owe across all my groups in Evenly?',
    short: 'See what you owe across groups',
    answer:
      'Tap the People tab to see Owed to you and You owe across every group and one-time split, and tap a person to see what is behind the amount.',
    sections: [
      {
        steps: [
          'Tap **People** at the bottom of the home screen.',
          'The top shows **Owed to you** and **You owe**. If you and a friend owe each other, you see one amount for that friend: the difference.',
          'Tap a person to see every expense and payment between you, in any group.',
          'To narrow it down, tap the bar at the top and pick one group or one-time splits.',
        ],
      },
    ],
    notes: [
      {
        heading: 'Every payment in one list',
        body: ['Tap **Payments** on the People tab to see each payment you made or received, by month.'],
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
      'Open the group\'s invite link on your phone, tap Join group, and pick the name your friends added you under when asked Is this you?, and its expenses move to your account.',
    sections: [
      {
        steps: [
          'Ask someone in the group for the invite link (**Add**, then **Share invite link**).',
          'Open it on your phone, signed in, and tap **Join group**.',
          'Under **Are any of these you?** (or **Is this you?**), tick the name you were added under, even a nickname.',
          'Tap **Confirm**, then **Yes, that\'s me**. The expenses move to your account.',
          'Repeat for each group.',
        ],
      },
    ],
    notes: [
      {
        heading: 'Already in the group?',
        body: ['The same question shows as a card at the top of the group\'s **Expenses** tab.'],
      },
      {
        heading: 'Careful with "None of these are me"',
        body: ['Tap it only if none of the names is you. Evenly will not ask about them again.'],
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
    dateModified: HELP_UPDATED_ISO,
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
    dateModified: HELP_UPDATED_ISO,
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

/**
 * `/llms.txt`: the whole help center as plain Markdown, so ChatGPT, Perplexity and other answer engines
 * can read every question, answer and step without rendering a page. Written by `prerender.mjs`.
 */
export function llmsTxt(origin: string): string {
  const lines = [
    '# Evenly',
    '',
    '> Evenly is an iPhone and Android app for splitting group expenses. It scans a receipt, splits a bill by item, evenly or by percentage, and lets friends pick what they had from a link in any browser, with no app or account. It tracks who owes whom; payments go through Venmo, Cash App, PayPal, Zelle or cash.',
    '',
    `Help center: ${origin}/help (updated ${HELP_UPDATED})`,
    '',
    '## Help articles',
    '',
    ...ARTICLES.map((a) => `- [${a.question}](${origin}${helpPath(a.slug)}): ${a.answer}`),
  ];
  for (const a of ARTICLES) {
    lines.push('', `## ${a.question}`, '', a.answer, '');
    for (const sec of a.sections) {
      if (sec.heading) lines.push(`### ${sec.heading}`, '');
      sec.steps.forEach((step, i) => lines.push(`${i + 1}. ${plain(step)}`));
      lines.push('');
    }
    for (const n of a.notes ?? []) lines.push(`**${n.heading}:** ${n.body.map(plain).join(' ')}`, '');
    lines.push(`Source: ${origin}${helpPath(a.slug)}`);
  }
  return lines.join('\n') + '\n';
}

/** JSON for an inline `<script type="application/ld+json">`: `<` escaped so no string can close the tag. */
export function jsonLdScript(data: object): string {
  return `<script type="application/ld+json">${JSON.stringify(data).replace(/</g, '\\u003c')}</script>`;
}

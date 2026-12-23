(function () {
  "use strict";

  const catalog = window.EVENLY_CATALOG;
  const state = {
    theme: localStorage.getItem("evenly-theme") || "light",
    query: "",
    button: { label: "Save expense", variant: "primary", small: false, disabled: false, icon: true, full: true }
  };

  const icons = {
    search: '<svg viewBox="0 0 24 24" aria-hidden="true"><circle cx="11" cy="11" r="7"></circle><path d="m20 20-4-4"></path></svg>',
    moon: '<svg viewBox="0 0 24 24" aria-hidden="true"><path d="M20 15.5A8 8 0 0 1 8.5 4 8 8 0 1 0 20 15.5Z"></path></svg>',
    sun: '<svg viewBox="0 0 24 24" aria-hidden="true"><circle cx="12" cy="12" r="4"></circle><path d="M12 2v2M12 20v2M4.93 4.93l1.42 1.42M17.66 17.66l1.41 1.41M2 12h2M20 12h2M4.93 19.07l1.42-1.42M17.66 6.34l1.41-1.41"></path></svg>',
    menu: '<svg viewBox="0 0 24 24" aria-hidden="true"><path d="M4 7h16M4 12h16M4 17h16"></path></svg>',
    plus: '<svg viewBox="0 0 24 24" aria-hidden="true"><path d="M12 5v14M5 12h14"></path></svg>',
    arrow: '<svg viewBox="0 0 24 24" aria-hidden="true"><path d="m9 18 6-6-6-6"></path></svg>',
    back: '<svg viewBox="0 0 24 24" aria-hidden="true"><path d="m15 18-6-6 6-6"></path></svg>',
    check: '<svg viewBox="0 0 24 24" aria-hidden="true"><path d="m5 12 4 4 10-10"></path></svg>',
    edit: '<svg viewBox="0 0 24 24" aria-hidden="true"><path d="m4 20 4.5-1 10-10-3.5-3.5-10 10L4 20Z"></path><path d="m13.5 6.5 3.5 3.5"></path></svg>',
    trash: '<svg viewBox="0 0 24 24" aria-hidden="true"><path d="M4 7h16M9 7V4h6v3M7 7l1 13h8l1-13M10 11v5M14 11v5"></path></svg>',
    receipt: '<svg viewBox="0 0 24 24" aria-hidden="true"><path d="M6 3h12v18l-3-2-3 2-3-2-3 2V3Z"></path><path d="M9 8h6M9 12h6"></path></svg>',
    user: '<svg viewBox="0 0 24 24" aria-hidden="true"><circle cx="12" cy="8" r="3"></circle><path d="M5 21a7 7 0 0 1 14 0"></path></svg>',
    users: '<svg viewBox="0 0 24 24" aria-hidden="true"><circle cx="9" cy="8" r="3"></circle><path d="M3 20a6 6 0 0 1 12 0M16 6a3 3 0 0 1 0 6M17 14a5 5 0 0 1 4 5"></path></svg>',
    chart: '<svg viewBox="0 0 24 24" aria-hidden="true"><path d="M4 20V10M10 20V4M16 20v-7M22 20H2"></path></svg>',
    settings: '<svg viewBox="0 0 24 24" aria-hidden="true"><circle cx="12" cy="12" r="3"></circle><path d="M19 12a7 7 0 0 0-.1-1l2-1.5-2-3.4-2.4 1A7 7 0 0 0 15 6l-.3-2.6h-4L10.4 6A7 7 0 0 0 8.9 7L6.5 6l-2 3.4 2 1.5a7 7 0 0 0 0 2.1l-2 1.5 2 3.4 2.4-1a7 7 0 0 0 1.5 1l.3 2.6h4L15 18a7 7 0 0 0 1.5-1l2.4 1 2-3.4-2-1.5a7 7 0 0 0 .1-1Z"></path></svg>'
  };

  const esc = (value) => String(value).replace(/[&<>"']/g, c => ({"&":"&amp;","<":"&lt;",">":"&gt;",'"':"&quot;","'":"&#039;"}[c]));
  const slug = value => value.toLowerCase().replace(/[^a-z0-9]+/g, "-").replace(/(^-|-$)/g, "");

  function route() {
    const raw = location.hash.replace(/^#\/?/, "") || "foundations";
    const [section, item] = raw.split("/");
    return { section: ["foundations", "components", "patterns", "screens", "flows"].includes(section) ? section : "foundations", item };
  }

  function navLink(path, label, count) {
    const current = route();
    const active = path === current.section || path === `${current.section}/${current.item}`;
    return `<a class="nav-link${active ? " active" : ""}" href="#/${path}"><span>${esc(label)}</span>${count != null ? `<span class="nav-count">${count}</span>` : ""}</a>`;
  }

  function shell() {
    const current = route();
    const componentGroups = [...new Set(catalog.components.map(x => x.group))];
    const screenFlows = [...new Set(catalog.screens.map(x => x.flow))];
    document.documentElement.dataset.theme = state.theme;
    document.querySelector('meta[name="theme-color"]').content = state.theme === "dark" ? "#000000" : "#ffffff";
    document.getElementById("app").innerHTML = `
      <header class="top-shell">
        <button class="icon-button menu-button" id="menu-button" aria-label="Open navigation">${icons.menu}</button>
        <a class="brand" href="#/foundations" aria-label="Evenly design system home"><span class="brand-mark">e</span><span>evenly</span><b>design system</b></a>
        <label class="search-box">${icons.search}<span class="sr-only">Search the design system</span><input id="global-search" type="search" placeholder="Search components, screens, flows" value="${esc(state.query)}"></label>
        <span class="version-pill">v${catalog.meta.version}</span>
        <button class="icon-button" id="theme-button" aria-label="Use ${state.theme === "dark" ? "light" : "dark"} theme">${state.theme === "dark" ? icons.sun : icons.moon}</button>
      </header>
      <div class="site-grid">
        <aside class="sidebar" id="sidebar" aria-label="Design system navigation">
          <nav>
            <div class="nav-section"><div class="nav-heading">System</div>
              ${navLink("foundations", "Foundations", 6)}
              ${navLink("components", "Components", catalog.components.length)}
              ${navLink("patterns", "Patterns", catalog.patterns.length)}
              ${navLink("screens", "Screens", catalog.screens.length)}
              ${navLink("flows", "Flows", catalog.flows.length)}
            </div>
            ${current.section === "components" ? `<div class="nav-section"><div class="nav-heading">Component groups</div>${componentGroups.map(g => navLink(`components/${slug(g)}`, g, catalog.components.filter(c => c.group === g).length)).join("")}</div>` : ""}
            ${current.section === "screens" ? `<div class="nav-section"><div class="nav-heading">Product areas</div>${screenFlows.map(g => navLink(`screens/${slug(g)}`, g, catalog.screens.filter(c => c.flow === g).length)).join("")}</div>` : ""}
          </nav>
          <div class="sidebar-foot"><span class="status-dot"></span><span>Compose inventory<br><b>${catalog.meta.updated}</b></span></div>
        </aside>
        <main id="content" tabindex="-1">${renderPage()}</main>
      </div>
      <button class="scrim" id="nav-scrim" aria-label="Close navigation"></button>`;
    bindShell();
    bindPage();
  }

  function pageHead(kicker, title, text, badges) {
    return `<section class="page-head"><div><span class="eyebrow">${esc(kicker)}</span><h1>${esc(title)}</h1><p>${esc(text)}</p></div><div class="head-badges">${badges.map(x => `<span>${esc(x)}</span>`).join("")}</div></section>`;
  }

  function renderPage() {
    const current = route();
    if (state.query.trim()) return renderSearch();
    if (current.section === "components") return renderComponents(current.item);
    if (current.section === "patterns") return renderPatterns();
    if (current.section === "screens") return renderScreens(current.item);
    if (current.section === "flows") return renderFlows();
    return renderFoundations();
  }

  function renderFoundations() {
    const f = catalog.foundations;
    return `
      ${pageHead("Foundations", "A calm system for shared money", "The decisions every Evenly screen inherits: color, type, spacing, shape, motion, and icon treatment.", ["Light + dark", "Android + iOS"])}
      <section class="principles-grid">${f.principles.map((p, i) => `<article class="principle"><span>0${i + 1}</span><h2>${p.title}</h2><p>${p.text}</p></article>`).join("")}</section>
      <section class="doc-section" id="color"><div class="section-title"><div><span class="eyebrow">Color</span><h2>Semantic palette</h2></div><p>Every token carries a job. Theme switches may change luminance or treatment without changing meaning.</p></div>${colorTable("Light", f.colors.light)}${colorTable("Dark", f.colors.dark)}</section>
      <section class="doc-section" id="type"><div class="section-title"><div><span class="eyebrow">Typography</span><h2>Readable first, expressive second</h2></div><p>IBM Plex Sans handles interface copy. IBM Plex Mono makes every amount align and scan quickly.</p></div><div class="type-list">${f.type.map((t, i) => `<div class="type-row"><span class="type-sample type-${i}">${esc(t[3])}</span><span>${esc(t[0])}</span><code>${esc(t[1])}</code><span>${esc(t[2])}</span></div>`).join("")}</div></section>
      <section class="doc-section split-doc"><div><div class="section-title compact"><div><span class="eyebrow">Spacing</span><h2>4dp base rhythm</h2></div></div><div class="spacing-list">${f.spacing.map(v => `<div><span style="width:${v * 2}px"></span><code>${v}</code></div>`).join("")}</div></div><div><div class="section-title compact"><div><span class="eyebrow">Shape</span><h2>Friendly, not soft</h2></div></div><div class="shape-list">${f.shapes.map(s => `<div><span style="border-radius:${Math.min(s[1], 28)}px"></span><b>${s[0]}</b><code>${s[1] === 999 ? "pill" : `${s[1]}dp`}</code></div>`).join("")}</div></div></section>
      <section class="doc-section split-doc"><div><div class="section-title compact"><div><span class="eyebrow">Motion</span><h2>Fast enough to feel direct</h2></div></div>${f.motion.map(m => `<div class="motion-row"><button class="motion-demo" data-duration="${m[1].split(" ")[0]}" aria-label="Play ${m[0]} motion"><span></span></button><div><b>${m[0]} · ${m[1]}</b><p>${m[2]}</p></div></div>`).join("")}</div><div><div class="section-title compact"><div><span class="eyebrow">Iconography</span><h2>Rounded line icons</h2></div></div><div class="icon-grid">${f.icons.map(i => `<div><span>${iconFor(i)}</span><code>${i}</code></div>`).join("")}</div></div></section>`;
  }

  function colorTable(title, tokens) {
    return `<div class="theme-palette ${title.toLowerCase()}"><h3>${title}</h3><div class="swatch-grid">${tokens.map(c => `<div class="swatch-card"><span class="swatch" style="background:${c[1]}"></span><div><b>${c[0]}</b><code>${c[1]}</code><small>${c[2]}</small></div></div>`).join("")}</div></div>`;
  }

  function renderComponents(groupSlug) {
    const group = groupSlug && [...new Set(catalog.components.map(c => c.group))].find(g => slug(g) === groupSlug);
    const items = group ? catalog.components.filter(c => c.group === group) : catalog.components;
    return `${pageHead("Components", group || "The reusable building blocks", group ? `All ${group.toLowerCase()} components in the shipped library.` : "Interactive examples mirror the public Ev* Compose API and expose every documented variant.", [String(items.length) + " shown", "Keyboard accessible"])}
      ${!group ? buttonLab() : ""}
      <div class="component-grid">${items.map(componentCard).join("")}</div>`;
  }

  function buttonLab() {
    const b = state.button;
    const previewClass = `ev-button ${b.variant}${b.small ? " small" : ""}${b.full ? " full" : ""}`;
    return `<section class="lab-card"><div class="lab-head"><div><span class="eyebrow">Interactive laboratory</span><h2>EvButton</h2><p>Change the public inputs and inspect the resulting hierarchy before opening Compose.</p></div><span class="compose-name">ButtonVariant</span></div><div class="lab-grid"><div class="lab-controls">
      <label>Label<input id="button-label" value="${esc(b.label)}"></label>
      <label>Variant<select id="button-variant">${["primary","secondary","dismiss","tonal","text","danger"].map(v => `<option value="${v}"${b.variant === v ? " selected" : ""}>${displayVariant(v)}</option>`).join("")}</select></label>
      <div class="check-row"><label><input id="button-small" type="checkbox"${b.small ? " checked" : ""}> Small</label><label><input id="button-icon" type="checkbox"${b.icon ? " checked" : ""}> Leading icon</label><label><input id="button-full" type="checkbox"${b.full ? " checked" : ""}> Full width</label><label><input id="button-disabled" type="checkbox"${b.disabled ? " checked" : ""}> Disabled</label></div>
      </div><div class="lab-stage"><button class="${previewClass}"${b.disabled ? " disabled" : ""}>${b.icon ? icons.plus : ""}<span>${esc(b.label || "Button")}</span></button></div></div><pre><code>${esc(`EvButton(\n    text = \"${b.label || "Button"}\",\n    onClick = onClick,\n    variant = ButtonVariant.${displayVariant(b.variant)},\n    enabled = ${!b.disabled},\n    small = ${b.small},\n    fillMaxWidth = ${b.full},\n)`)}</code></pre></section>`;
  }

  function componentCard(c) {
    return `<article class="catalog-card" id="${c.id}"><div class="catalog-meta"><span>${esc(c.group)}</span><code>${esc(c.compose)}</code></div><h2>${esc(c.name)}</h2><p>${esc(c.summary)}</p><div class="demo-stage demo-${c.demo}">${demo(c.demo)}</div><div class="variant-list">${c.variants.map(v => `<span>${esc(v)}</span>`).join("")}</div><details><summary>Compose example</summary><pre><code>${esc(c.code)}</code></pre></details></article>`;
  }

  function demo(type) {
    switch (type) {
      case "buttons": return `<div class="stack">${["primary","secondary","dismiss","tonal","text","danger"].map(v => `<button class="ev-button ${v}">${displayVariant(v)}</button>`).join("")}</div>`;
      case "oauth": return `<button class="oauth"><b>G</b>Continue with Google</button><button class="oauth"><b>●</b>Continue with Apple</button>`;
      case "fab": return `<button class="fab">${icons.plus}<span>Add expense</span></button><button class="fab round" aria-label="Add expense">${icons.plus}</button>`;
      case "chips": return `<div class="wrap">${["neutral","blue","solid","amber","red","green","credit","ghost","owe","owed"].map(v => `<span class="chip ${v}">${v === "owe" ? "you owe" : v === "owed" ? "owes you" : v}</span>`).join("")}</div>`;
      case "participants": return `<span class="participant"><i>AR</i>Alex</span><span class="participant selected"><i>${icons.check}</i>Alex</span>`;
      case "segmented": return `<div class="segmented">${["Even","Share","%","Exact"].map((x,i) => `<button class="${i===0?"on":""}">${x}</button>`).join("")}</div>`;
      case "controls": return `<div class="control-row"><span class="toggle on"><i></i></span><span class="toggle"><i></i></span><span class="radio on"></span><span class="radio"></span><span class="checkbox on">${icons.check}</span><span class="checkbox"></span></div>`;
      case "fields": return `<label class="field"><b>Description</b><span class="input focus">Dinner at La Negra</span><small>Use the receipt's merchant name.</small></label><label class="field error"><b>Amount</b><span class="input">$0.00</span><small>Enter an amount greater than zero.</small></label>`;
      case "select": return `<label class="field"><b>Currency</b><span class="input select">USD <i>${icons.arrow}</i></span></label>`;
      case "amount-input": return `<div class="amount-input"><small>Amount</small><strong>$148.20</strong><span>USD</span></div>`;
      case "payments": return `<div class="payment-row"><span>V</span><div><b>Venmo</b><small>@alex-rivera</small></div><em>Preferred</em></div><div class="payment-row"><span>$</span><div><b>Cash App</b><small>Add handle</small></div>${icons.arrow}</div>`;
      case "emoji": return `<div class="emoji-grid">${["🏠","✈️","🍜","🎉","🏕️","⚽","🎓","🎸"].map((x,i)=>`<button class="${i===1?"selected":""}">${x}</button>`).join("")}</div>`;
      case "cards": return `<div class="mini-card"><b>Outlined card</b><small>Page surface and hairline border</small></div><div class="mini-card filled"><b>Filled card</b><small>Recessed grouped content</small></div>`;
      case "rows": return expenseRows();
      case "amounts": return `<div class="amount-examples"><span class="money"><b>$24.99</b><s>$48.00</s></span><span class="money settled"><b>$0.00</b><s>$24.99</s></span><strong>$148.20</strong></div>`;
      case "avatars": return `<div class="avatar-row"><span class="avatar xs">M</span><span class="avatar sm">B</span><span class="avatar">AR</span><span class="avatar lg me">YOU</span><span class="avatar-stack"><i>A</i><i>B</i><i>M</i><i>+2</i></span></div>`;
      case "donut": return `<div class="donut"></div><div><b>Food</b><p class="muted">54% · $248.20</p></div>`;
      case "wordmark": return `<div class="wordmarks"><div><span class="brand-mark large">e</span><b>evenly</b></div><div class="inverse"><span class="brand-mark large">e</span><b>evenly</b></div></div>`;
      case "icons": return `<div class="icon-grid compact">${["receipt","users","chart","settings","search","check"].map(i=>`<div>${icons[i]}<code>${i}</code></div>`).join("")}</div>`;
      case "utilities": return `<div class="utility-demo"><span class="section-label">UNRESOLVED BILLS</span><i class="divider"></i><span class="unread-dot"></span></div>`;
      case "topbar": return `<div class="phone-strip"><button>${icons.back}</button><b>Group settings</b><button>${icons.settings}</button></div><div class="phone-strip center"><button>${icons.back}</button><b>What changed<small>3 new changes</small></b><button>•••</button></div>`;
      case "bottomnav": return `<div class="nav-demo android">${bottomItems()}</div><div class="nav-demo ios">${bottomItems()}</div>`;
      case "subtabs": return `<div class="subtabs"><button class="on">Active</button><button>All</button><button>Settled</button></div>`;
      case "feedback": return `<div class="banner offline">Offline. Your changes will sync.</div><div class="banner warning">3 conflicts need your attention.</div><span class="pending">Pending sync</span><div class="progress"><i></i></div>`;
      case "loading": return `<div class="skeleton-row"><i></i><span><b></b><small></small></span></div><span class="spinner"></span>`;
      case "empty": return `<div class="empty-state"><span>${icons.users}</span><b>No groups yet</b><p>Create a group to start tracking who owes whom.</p><button class="ev-button tonal small">Create group</button></div>`;
      case "refresh": return `<span class="spinner"></span><div class="toast">Couldn't refresh. Check your connection and try again.</div>`;
      case "toast": return `<div class="toast">Expense saved</div><div class="toast"><span>Expense removed</span><button>Undo</button></div>`;
      case "overlays": return `<div class="overlay-demo"><div class="sheet"><i></i><b>Paid by</b><p>Choose the person who covered this expense.</p>${personRows()}</div><div class="modal"><b>Remove Maya?</b><p>Her claims on this bill will be discarded.</p><div><button>Keep</button><button class="danger-text">Remove</button></div></div></div>`;
      case "notifications": return `<div class="permission"><span>${icons.receipt}</span><h3>Turn on notifications</h3><p>Evenly tells you when a friend adds a bill you're on or pays you back.</p><button class="ev-button primary">Continue</button><button class="ev-button text">Not now</button></div>`;
      case "camera": return `<div class="permission"><span>${icons.receipt}</span><h3>Use your camera to scan</h3><p>Evenly reads the receipt so you can assign items faster.</p><button class="ev-button primary">Continue</button><button class="ev-button text">Not now</button></div>`;
      case "keyboard": return `<div class="keyboard-demo"><span>$42.00</span><div><b>123</b><b>456</b><b>789</b><button>Done</button></div></div>`;
      default: return "";
    }
  }

  function renderPatterns() {
    return `${pageHead("Patterns", "Components working together", "Repeatable interaction decisions for the places where visual consistency alone is not enough.", [String(catalog.patterns.length) + " patterns", "Product rules included"])}<div class="pattern-grid">${catalog.patterns.map(p => `<article class="pattern-card" id="${p.id}"><div class="pattern-copy"><span class="eyebrow">${esc(p.category)}</span><h2>${esc(p.title)}</h2><p>${esc(p.rule)}</p><div class="pieces">${p.pieces.map(x=>`<span>${esc(x)}</span>`).join("")}</div></div><div class="pattern-demo demo-${p.demo}">${patternDemo(p.demo)}</div></article>`).join("")}</div>`;
  }

  function patternDemo(type) {
    if (type === "editor") return phone("Add expense", `<div class="amount-input"><small>Amount</small><strong>$148.20</strong></div><div class="question"><b>How should it be divided?</b><button class="choice active">Divide it</button><button class="choice">By what each had</button></div><label class="field"><b>Description</b><span class="input">Dinner</span></label><button class="ev-button primary full">Continue</button>`);
    if (type === "assignment") return phone("Who had what?", `<div class="progress"><i style="width:45%"></i></div><p class="muted">4 of 9 items assigned</p>${["Margherita pizza · $18.00","Pasta · $22.00","Sparkling water × 3 · $12.00"].map((x,i)=>`<div class="claim-item"><b>${x}</b><div><span class="participant ${i===0?"selected":""}"><i>${i===0?icons.check:"A"}</i>Alex</span><span class="participant"><i>M</i>Maya</span></div></div>`).join("")}`);
    if (type === "balances") return phone("Balances", `<span class="section-label">YOU OWE</span><div class="balance-person"><span class="avatar">M</span><div><b>Maya</b><small>3 expenses</small></div><span class="chip owe">$42.00</span></div><span class="section-label">OWES YOU</span><div class="balance-person"><span class="avatar">A</span><div><b>Andrew</b><small>2 expenses</small></div><span class="chip owed">$18.40</span></div>`);
    if (type === "validation") return phone("Add expense", `<label class="field error"><b>Description</b><span class="input">What was it for?</span><small>Add a description to continue.</small></label><label class="field"><b>Amount</b><span class="input">$48.00</span></label><button class="ev-button primary full">Save expense</button>`);
    if (type === "sheet-choice") return `<div class="overlay-comparison"><div>${phone("Scan receipt", `<div class="scan-card">${icons.receipt}<b>Scan a receipt</b><small>Camera · Photos · Files</small></div><div class="sheet mini"><i></i><b>Camera access</b></div>`)}</div><div>${phone("Expense", `<div class="mini-card"><b>Dinner</b><small>$48.00</small></div><div class="sheet dim mini"><i></i><b>Paid by</b></div>`)}</div></div>`;
    if (type === "loading-pattern") return phone("Expenses", `<div class="skeleton-row"><i></i><span><b></b><small></small></span></div><div class="skeleton-row"><i></i><span><b></b><small></small></span></div><div class="skeleton-row"><i></i><span><b></b><small></small></span></div>`);
    if (type === "offline") return phone("Expenses", `<div class="banner offline">Offline. Your changes will sync.</div>${expenseRows()}<span class="pending">Pending sync</span>`);
    if (type === "destructive") return phone("Group settings", `<div class="modal inline"><b>Delete Beach weekend?</b><p>You can restore it for 30 days.</p><div><button>Cancel</button><button class="danger-text">Delete</button></div></div><div class="toast"><span>Group deleted</span><button>Undo</button></div>`);
    if (type === "receipt") return phone("Receipt", `<div class="receipt-paper"><b>LA NEGRA</b><span>Pizza&nbsp;&nbsp;&nbsp;&nbsp;$18.00</span><span>Pasta&nbsp;&nbsp;&nbsp;&nbsp;$22.00</span><span>Tax&nbsp;&nbsp;&nbsp;&nbsp;$3.20</span><strong>TOTAL&nbsp;&nbsp;$43.20</strong></div><div class="filmstrip"><i></i><i></i><i></i></div>`);
    if (type === "platform-nav") return `<div class="overlay-comparison"><div>${phone("Android", `<div class="nav-spacer"></div><div class="nav-demo android">${bottomItems()}</div>`)}</div><div>${phone("iOS", `<div class="nav-spacer"></div><div class="nav-demo ios">${bottomItems()}</div>`)}</div></div>`;
    if (type === "large-picker") return phone("People", `<p class="muted">8 people selected</p><div class="mini-card"><b>Alex, Maya, Andrew +5</b><small>Tap to search and change</small></div><div class="field"><span class="input">${icons.search} Search people</span></div>${personRows()}`);
    if (type === "web-claim") return phone("Share bill", `<div class="qr"><i></i><i></i><i></i><i></i></div><b class="center-text">Scan to claim items</b><p class="muted center-text">Anyone with this link can access this bill for 72 hours.</p><button class="ev-button primary full">Share link</button><button class="ev-button text">Invite to the group instead</button><small class="center-text">This bill only</small>`);
    return "";
  }

  function renderScreens(flowSlug) {
    const flow = flowSlug && [...new Set(catalog.screens.map(s => s.flow))].find(g => slug(g) === flowSlug);
    const screens = flow ? catalog.screens.filter(s => s.flow === flow) : catalog.screens;
    return `${pageHead("Screens", flow || "The current product surface", flow ? `Every documented screen in ${flow}.` : "Every current route, root tab, and important local overlay, grouped by the job it helps complete.", [String(screens.length) + " shown", String(catalog.screens.length) + " total"])}<div class="screen-grid">${screens.map(screenCard).join("")}</div>`;
  }

  function screenCard(s) {
    return `<article class="screen-card"><div class="screen-meta"><span>${esc(s.flow)}</span><code>${esc(s.route)}</code></div>${screenPreview(s)}<div class="screen-copy"><h2>${esc(s.name)}</h2><p>${esc(s.note)}</p><code>${esc(s.source)}</code></div></article>`;
  }

  function screenPreview(s) {
    const content = screenContent(s.template);
    return `<div class="phone-frame"><div class="phone-status"><span>9:41</span><span>● ◔</span></div><div class="phone-screen ${s.template}">${content}</div><div class="home-indicator"></div></div>`;
  }

  function screenContent(t) {
    const top = title => `<div class="mini-top"><button>${icons.back}</button><b>${title}</b><button>•••</button></div>`;
    if (t === "splash") return `<div class="splash-screen"><span class="brand-mark giant">e</span><b>evenly</b></div>`;
    if (t === "welcome") return `<div class="welcome-visual"><span class="avatar">A</span><span class="line"></span><span class="avatar me">YOU</span></div><h3>Know where you stand</h3><p>Shared expenses stay clear from dinner to settle-up.</p><div class="pager-dots"><i></i><i></i><i></i></div><button class="ev-button primary full">Continue</button>`;
    if (t === "signin") return `<div class="screen-brand"><span class="brand-mark large">e</span><b>evenly</b></div><h3>Welcome back</h3><button class="oauth"><b>G</b>Continue with Google</button><button class="oauth"><b>●</b>Continue with Apple</button><span class="or">or</span><label class="field"><span class="input">Email address</span></label><button class="ev-button primary full">Continue</button>`;
    if (t === "magic") return `${top("Check your email")}<div class="empty-state compact"><span>✉</span><b>We sent a sign-in link</b><p>Open it on this device to continue.</p></div><button class="ev-button text">Resend code</button>`;
    if (t === "onboarding") return `${top("Your profile")}<div class="avatar lg me">AR</div><label class="field"><b>Name</b><span class="input">Alex Rivera</span></label><label class="field"><b>Default currency</b><span class="input select">USD ${icons.arrow}</span></label><button class="ev-button primary full">Continue</button>`;
    if (t === "pending-delete") return `<div class="empty-state"><span>!</span><b>Your account is scheduled for deletion</b><p>Restore it now or sign out.</p><button class="ev-button primary">Restore account</button><button class="ev-button secondary">Sign out</button></div>`;
    if (t === "home") return `<div class="large-head"><span><small>GOOD EVENING</small><b>Your groups</b></span><button>${icons.plus}</button></div><div class="group-card"><span>✈️</span><div><b>Lisbon weekend</b><small>3 unresolved expenses</small></div><span class="chip owe">$84.20</span></div><div class="group-card"><span>🏠</span><div><b>Apartment 4B</b><small>All settled up</small></div><span class="chip green">Settled</span></div>${rootNav("groups")}`;
    if (t === "new-group") return `${top("New group")}<div class="emoji-hero">✈️</div><label class="field"><b>Group name</b><span class="input focus">Lisbon weekend</span></label><label class="field"><b>Currency</b><span class="input select">USD ${icons.arrow}</span></label><button class="ev-button primary full">Create group</button>`;
    if (t === "join") return `${top("Join group")}<div class="empty-state compact"><span>🏕️</span><b>Summer camping</b><p>Maya invited you to join 6 people.</p></div><button class="ev-button primary full">Join group</button><button class="ev-button text">Not now</button>`;
    if (t === "archived") return `${top("Archived groups")}<div class="group-card"><span>🎓</span><div><b>Graduation trip</b><small>Archived Jun 4</small></div>${icons.arrow}</div>`;
    if (t === "deleted") return `${top("Recently deleted")}<div class="group-card"><span>🏠</span><div><b>Old apartment</b><small>Deletes permanently in 24 days</small></div><button class="text-action">Restore</button></div>`;
    if (t === "expenses") return `${top("Lisbon weekend")}<div class="subtabs"><button class="on">Active</button><button>All</button><button>Settled</button></div><span class="section-label">TODAY</span>${expenseRows()}<button class="fab mini-fab">${icons.plus}</button>${groupNav("expenses")}`;
    if (t === "balances") return `${top("Lisbon weekend")}<span class="section-label">YOU OWE</span><div class="balance-person"><span class="avatar">M</span><div><b>Maya</b><small>3 expenses</small></div><span class="chip owe">$42</span></div><span class="section-label">OWES YOU</span><div class="balance-person"><span class="avatar">A</span><div><b>Andrew</b><small>2 expenses</small></div><span class="chip owed">$18</span></div>${groupNav("balances")}`;
    if (t === "conflicts") return `${top("Lisbon weekend")}<div class="banner warning">2 conflicts need attention</div><div class="mini-card"><b>Is “Alex R.” you?</b><small>Added by Maya · 4 expenses</small><button class="ev-button tonal small">That's me</button><button class="ev-button text small">Not me</button></div>${groupNav("conflicts")}`;
    if (t === "overview") return `${top("Lisbon weekend")}<div class="hero-stat"><small>TOTAL SPENT</small><b>$1,248.20</b></div><div class="chart-row"><div class="donut"></div><div><b>Food</b><small>54% · $674</small></div></div><div class="mini-card"><b>8 people · 23 expenses</b><small>May 18 to May 22</small></div>${groupNav("overview")}`;
    if (t === "search") return `<div class="search-top">${icons.search}<input value="dinner"><button>Cancel</button></div><span class="section-label">2 RESULTS</span>${expenseRows()}`;
    if (t === "filter") return `${top("Expenses")}<div class="sheet embedded"><i></i><b>Filter expenses</b><label class="field"><b>Status</b><div class="wrap"><span class="chip solid">Active</span><span class="chip ghost">Settled</span></div></label><label class="field"><b>Paid by</b><span class="participant selected"><i>${icons.check}</i>Alex</span></label><button class="ev-button primary full">Apply filters</button></div>`;
    if (t === "group-deleted") return `<div class="empty-state"><span>!</span><b>This group is no longer available</b><p>It may have been deleted or you may have been removed.</p><button class="ev-button primary">Back to groups</button></div>`;
    if (t === "add-expense") return `${top("Add expense")}<div class="amount-input"><small>Amount</small><strong>$148.20</strong></div><div class="segmented"><button class="on">Divide</button><button>Itemize</button></div><label class="field"><b>Description</b><span class="input">Dinner</span></label><div class="mini-card"><b>People</b><small>Alex, Maya, Andrew +2</small></div><button class="ev-button primary full">Continue</button>`;
    if (t === "expense-detail") return `${top("Expense")}<div class="hero-stat"><small>YOU OWE MAYA</small><b>$24.99</b><button class="ev-button secondary full">${icons.edit} Edit bill</button></div><div class="mini-card"><b>Dinner at La Negra</b><small>Maya paid · May 20</small></div><span class="section-label">YOUR SHARE</span><div class="mini-card"><b>Pizza + pasta</b><small>$48.00 original · $24.99 remaining</small></div><button class="ev-button tonal full">Settle up</button><button class="ev-button danger full">${icons.trash} Delete bill</button><small class="muted">Moves to Recently deleted for 30 days.</small>`;
    if (t === "bill-edit") return `${top("Edit bill")}<div class="bill-line"><b>Margherita pizza</b><span>$18.00</span></div><div class="bill-line"><b>Pasta × 2</b><span>$44.00</span></div><button class="text-action">+ Add item</button><div class="mini-card"><b>People</b><small>5 selected</small></div><div class="mini-card"><b>Paid by</b><small>Maya</small></div><button class="ev-button primary full">Save bill</button>`;
    if (t === "receipt-viewer") return `${top("Receipt 1 of 3")}<button class="icon-action" aria-label="Delete receipt">${icons.trash}</button><div class="receipt-paper large"><b>LA NEGRA</b><span>Pizza&nbsp;&nbsp;&nbsp;$18.00</span><span>Pasta&nbsp;&nbsp;&nbsp;$22.00</span><strong>TOTAL&nbsp;&nbsp;$43.20</strong></div><div class="filmstrip"><i></i><i></i><i></i></div>`;
    if (t === "finish-bill") return `${top("Finish splitting")}<b class="center-text">How should everyone pick their items?</b><div class="bill-line"><b>Friday dinner · 3 items</b><span>$60.00</span></div><button class="ev-button primary full">Assign on this phone</button><button class="ev-button secondary full">Show the QR code</button>`;
    if (t === "bill-review") return `${top("Review assignments")}<small class="muted">2 of 3 items assigned</small><div class="bill-line"><b>Lemonades · still needs someone</b><span>Assign</span></div><div class="bill-line"><b>You</b><span>$24.00</span></div><div class="bill-line"><b>Not assigned</b><span>$15.00</span></div><button class="ev-button secondary full">I'll pick more later</button><button class="ev-button primary full">I've picked all mine</button>`;
    if (t === "claim") return `${top("Who had what?")}<div class="progress"><i style="width:48%"></i></div><small class="muted">4 of 9 items assigned</small><div class="claim-item"><b>Margherita pizza · $18.00</b><div><span class="participant selected"><i>${icons.check}</i>Alex</span></div></div><div class="claim-item"><b>Pasta × 2 · $44.00</b><div><span class="participant"><i>M</i>Maya</span><span class="participant"><i>A</i>Alex</span></div></div>`;
    if (t === "claim-progress") return `${top("Claim progress")}<div class="hero-stat"><small>4 OF 6 PEOPLE DONE</small><b>67%</b></div>${personRows()}<button class="ev-button secondary full">Share the link again</button>`;
    if (t === "share-bill") return `${top("Share bill")}<div class="qr small"><i></i><i></i><i></i><i></i></div><b class="center-text">Scan to claim items</b><p class="muted center-text">Available for 72 hours. This bill only.</p><button class="ev-button primary full">Share link</button>`;
    if (t === "changes") return `${top("What changed")}<div class="timeline"><i></i><div><b>Maya changed “Pasta”</b><small>$18.00 → $22.00 · 2m ago</small><button class="text-action">Undo</button></div></div><div class="timeline"><i></i><div><b>Andrew added dessert</b><small>$12.00 · 8m ago</small></div></div>`;
    if (t === "settle-person") return `${top("Settle Maya")}<div class="hero-stat"><small>YOU OWE</small><b>$42.00</b></div><div class="check-expense"><span class="checkbox on">${icons.check}</span><div><b>Dinner</b><small>$24.99</small></div></div><div class="check-expense"><span class="checkbox on">${icons.check}</span><div><b>Taxi</b><small>$17.01</small></div></div><button class="ev-button primary full">Pay with Venmo</button>`;
    if (t === "settle-single") return `${top("Expense")}<div class="sheet embedded"><i></i><b>Record payment</b><div class="amount-input"><small>Amount</small><strong>$24.99</strong></div><button class="ev-button primary full">Mark as paid</button><button class="ev-button tonal full">Not yet</button></div>`;
    if (t === "settings") return `<div class="large-head"><span><small>ACCOUNT</small><b>Settings</b></span><span class="avatar me">AR</span></div>${settingsRows(["Payment apps","Appearance","Notifications","Feedback","About Evenly"])}${rootNav("settings")}`;
    if (t === "group-settings") return `${top("Group settings")}<span class="section-label">GROUP</span>${settingsRows(["Members · 8","Invite people","Categories","Export CSV"])}<span class="section-label">DANGER ZONE</span><button class="ev-button danger full">Delete group</button>`;
    if (t === "categories") return `${top("Categories")}<div class="category-row"><span>🍜</span><b>Food</b><small>12 expenses</small>${icons.arrow}</div><div class="category-row"><span>🚕</span><b>Transport</b><small>5 expenses</small>${icons.arrow}</div><button class="ev-button tonal full">Add category</button>`;
    if (t === "payment-apps") return `${top("Payment apps")}<p class="muted">Choose how friends can pay you.</p>${demo("payments")}<div class="payment-row"><span>P</span><div><b>PayPal</b><small>Add handle</small></div>${icons.arrow}</div>`;
    if (t === "feedback") return `${top("Send feedback")}<div class="segmented"><button class="on">Idea</button><button>Problem</button><button>Other</button></div><label class="field"><b>Message</b><span class="input textarea">Tell us what happened...</span></label><label class="consent"><span class="checkbox on">${icons.check}</span><small>Include app diagnostics</small></label><button class="ev-button primary full">Send feedback</button>`;
    if (t === "reconcile") return `${top("Is this you?")}<div class="identity-pair"><span class="avatar lg me">AR</span><span>+</span><span class="avatar lg">A</span></div><h3>Connect “Alex” to your account?</h3><p class="muted">Their expenses and balances will become yours.</p><button class="ev-button primary full">That's me</button><button class="ev-button secondary full">Keep separate</button>`;
    if (t === "people") return `<div class="mini-top"><b>People</b></div><label class="field"><span class="input select">All groups ${icons.arrow}</span></label><div class="hero-stat"><small>OWED TO YOU</small><b>$426.69</b></div><div class="hero-stat"><small>YOU OWE</small><b>$30.00</b></div><div class="check-expense"><div><b>Purity</b><small>owes you · New York, DC trip</small></div></div><div class="check-expense"><div><b>Purity</b><small>you owe · DC trip</small></div></div><div class="check-expense"><div><b>Payments</b><small>5</small></div></div>`;
    if (t === "person") return `${top("Purity")}<label class="field"><span class="input select">All groups ${icons.arrow}</span></label><div class="hero-stat"><small>OWES YOU</small><b>$426.69</b></div><button class="ev-button primary full">Record payment</button><div class="hero-stat"><small>YOU OWE</small><b>$30.00</b></div><button class="ev-button secondary full">Pay Purity</button>`;
    if (t === "payments") return `${top("Payments")}<label class="field"><span class="input select">All groups ${icons.arrow}</span></label><div class="check-expense"><div><b>You paid Kip</b><small>Nov 20 · New York · Change</small></div></div><div class="check-expense"><div><b>Purity paid you</b><small>Nov 18 · New York · Change</small></div></div>`;
    if (t === "combine-person") return `${top("Who else is Maya?")}<div class="check-expense"><div><b>Maya is me</b></div></div><small>SAME NAME</small><div class="check-expense"><div><b>Maya</b><small>Lisbon · owes you $50.00</small></div></div><small>SAME GROUP</small><div class="check-expense"><div><b>Kofi</b><small>Flat bills</small></div></div><small>EVERYONE ELSE</small><div class="check-expense"><div><b>Wilson</b><small>Escape room · owes you $59.85</small></div></div>`;
    return `${top("Evenly")}<div class="empty-state"><span>${icons.receipt}</span><b>${esc(t)}</b></div>`;
  }

  function renderFlows() {
    return `${pageHead("Flows", "How the product moves", "End-to-end journeys expose the destination, decision points, and return path for current Evenly behavior.", [String(catalog.flows.length) + " journeys", "Current routes"])}<div class="flow-list">${catalog.flows.map((f,i) => `<article class="flow-card"><div class="flow-number">${String(i+1).padStart(2,"0")}</div><div class="flow-copy"><h2>${esc(f.name)}</h2><p>${esc(f.intent)}</p></div><div class="flow-nodes">${f.nodes.map((n,j)=>`<span>${esc(n)}</span>${j < f.nodes.length - 1 ? icons.arrow : ""}`).join("")}</div></article>`).join("")}</div><section class="flow-legend"><div><b>Route boundary</b><p>A new navigation destination with Back behavior.</p></div><div><b>Local state</b><p>A tab or overlay that keeps its host screen alive.</p></div><div><b>External handoff</b><p>A link or payment app with an explicit return and confirmation.</p></div></section>`;
  }

  function renderSearch() {
    const q = state.query.trim().toLowerCase();
    const components = catalog.components.filter(x => [x.name,x.compose,x.summary,x.group,...x.variants].join(" ").toLowerCase().includes(q));
    const patterns = catalog.patterns.filter(x => [x.title,x.rule,x.category,...x.pieces].join(" ").toLowerCase().includes(q));
    const screens = catalog.screens.filter(x => [x.name,x.route,x.source,x.flow,x.note].join(" ").toLowerCase().includes(q));
    const flows = catalog.flows.filter(x => [x.name,x.intent,...x.nodes].join(" ").toLowerCase().includes(q));
    const total = components.length + patterns.length + screens.length + flows.length;
    return `${pageHead("Search", `${total} result${total===1?"":"s"} for “${state.query}”`, "Search includes names, Compose APIs, variants, source files, rules, routes, and flow steps.", ["Live results"])}${components.length?`<section class="result-section"><h2>Components</h2><div class="result-list">${components.map(x=>resultLink("components",x.id,x.name,`${x.compose} · ${x.group}`)).join("")}</div></section>`:""}${patterns.length?`<section class="result-section"><h2>Patterns</h2><div class="result-list">${patterns.map(x=>resultLink("patterns",x.id,x.title,x.category)).join("")}</div></section>`:""}${screens.length?`<section class="result-section"><h2>Screens</h2><div class="result-list">${screens.map(x=>resultLink("screens",slug(x.flow),x.name,`${x.route} · ${x.source}`)).join("")}</div></section>`:""}${flows.length?`<section class="result-section"><h2>Flows</h2><div class="result-list">${flows.map(x=>resultLink("flows","",x.name,x.intent)).join("")}</div></section>`:""}${!total?`<div class="no-results"><span>${icons.search}</span><h2>No matching design entry</h2><p>Try a component name, route, state, or Compose symbol.</p></div>`:""}`;
  }

  function resultLink(section, item, title, meta) {
    return `<a href="#/${section}${item?`/${item}`:""}" data-scroll="${item}"><span><b>${esc(title)}</b><small>${esc(meta)}</small></span>${icons.arrow}</a>`;
  }

  function bindShell() {
    document.getElementById("theme-button").addEventListener("click", () => {
      state.theme = state.theme === "dark" ? "light" : "dark";
      localStorage.setItem("evenly-theme", state.theme);
      shell();
    });
    const input = document.getElementById("global-search");
    input.addEventListener("input", e => { state.query = e.target.value; document.getElementById("content").innerHTML = renderPage(); bindPage(); });
    input.addEventListener("keydown", e => { if (e.key === "Escape") { state.query = ""; e.target.value = ""; document.getElementById("content").innerHTML = renderPage(); bindPage(); } });
    const sidebar = document.getElementById("sidebar");
    const scrim = document.getElementById("nav-scrim");
    document.getElementById("menu-button").addEventListener("click", () => { sidebar.classList.add("open"); scrim.classList.add("show"); });
    scrim.addEventListener("click", closeNav);
    sidebar.querySelectorAll("a").forEach(a => a.addEventListener("click", closeNav));
    function closeNav(){ sidebar.classList.remove("open"); scrim.classList.remove("show"); }
  }

  function bindPage() {
    document.querySelectorAll(".motion-demo").forEach(button => button.addEventListener("click", () => {
      const dot = button.querySelector("span");
      dot.style.transitionDuration = `${button.dataset.duration}ms`;
      button.classList.remove("play");
      requestAnimationFrame(() => requestAnimationFrame(() => button.classList.add("play")));
      setTimeout(() => button.classList.remove("play"), Number(button.dataset.duration) + 120);
    }));
    const ids = ["button-label","button-variant","button-small","button-icon","button-full","button-disabled"];
    ids.forEach(id => { const el = document.getElementById(id); if (el) el.addEventListener(el.type === "text" ? "input" : "change", updateButtonLab); });
  }

  function updateButtonLab() {
    state.button = {
      label: document.getElementById("button-label").value,
      variant: document.getElementById("button-variant").value,
      small: document.getElementById("button-small").checked,
      icon: document.getElementById("button-icon").checked,
      full: document.getElementById("button-full").checked,
      disabled: document.getElementById("button-disabled").checked
    };
    const main = document.getElementById("content");
    main.innerHTML = renderComponents(route().item);
    bindPage();
  }

  function displayVariant(v) { return v.split("-").map(x => x[0].toUpperCase()+x.slice(1)).join(""); }
  function iconFor(name) { const map={add:"plus",back:"back",chart:"chart",check:"check",group:"users",receipt:"receipt",search:"search",settings:"settings"}; return icons[map[name] || "receipt"]; }
  function expenseRows(){ return `<div class="expense-row"><span class="icon-tile">🍜</span><div><b>Dinner at La Negra</b><small>Maya paid · you owe</small></div><span class="money"><b>$24.99</b><s>$48.00</s></span></div><div class="expense-row"><span class="icon-tile">🚕</span><div><b>Airport taxi</b><small>You paid · settled</small></div><span class="chip green">Settled</span></div>`; }
  function personRows(){ return `<div class="person-row"><span class="avatar me">AR</span><div><b>Alex</b><small>You · done</small></div><span>${icons.check}</span></div><div class="person-row"><span class="avatar">M</span><div><b>Maya</b><small>2 items left</small></div><span class="chip amber">Pending</span></div>`; }
  function bottomItems(){ return `<button class="on">${icons.receipt}<small>Expenses</small></button><button>${icons.users}<small>Balances</small></button><button>${icons.chart}<small>Overview</small></button>`; }
  function rootNav(on){ return `<div class="bottom-fixed nav-demo ios"><button class="${on==="groups"?"on":""}">${icons.users}<small>Groups</small></button><button class="${on==="settings"?"on":""}">${icons.settings}<small>Settings</small></button></div>`; }
  function groupNav(on){ return `<div class="bottom-fixed nav-demo android"><button class="${on==="expenses"?"on":""}">${icons.receipt}<small>Expenses</small></button><button class="${on==="balances"?"on":""}">${icons.users}<small>Balances</small></button><button class="${on==="conflicts"?"on":""}">!<small>Conflicts</small></button><button class="${on==="overview"?"on":""}">${icons.chart}<small>Overview</small></button></div>`; }
  function settingsRows(labels){ return `<div class="settings-list">${labels.map(x=>`<div><b>${x}</b>${icons.arrow}</div>`).join("")}</div>`; }
  function phone(title, content){ return `<div class="pattern-phone"><div class="phone-status"><span>9:41</span><span>● ◔</span></div><div class="mini-top"><button>${icons.back}</button><b>${title}</b><button>•••</button></div><div class="pattern-phone-body">${content}</div><div class="home-indicator"></div></div>`; }

  addEventListener("hashchange", () => { state.query = ""; shell(); scrollTo({top:0, behavior:"instant"}); });
  shell();
})();

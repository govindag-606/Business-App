/* Makes every <select data-search="hint"> searchable: type part of the name, in any order. The select stays and is what the form sends.
   data-suggested="3,7" puts these options first while nothing is typed.
   <input data-search-url="/products/hsn"> asks the server instead and takes the code that is picked; what is typed stays allowed.
   data-search-from: id of the field to search for while it is empty; data-search-tells: id of the text that says what the code stands for. */
(function () {
    let open = null;      // { select (null for a field that asks the server), input, list, options, at }
    let asked = 0;        // the answer to an older question is dropped

    const words = (s) => s.toLowerCase().split(/[^\p{L}\d]+/u).filter(Boolean);

    function close() {
        if (!open) return;
        open.list.remove();
        open.input.setAttribute('aria-expanded', 'false');
        if (open.select) show(open.select, open.input);
        if (open.select && document.activeElement === open.input) open.input.select();      // typing starts a new search
        open = null;
    }
    function show(select, input) {
        const chosen = select.selectedOptions[0];
        input.value = chosen && chosen.value ? chosen.textContent.trim() : '';
    }
    function choose(option) {
        const field = open.select || open.input;
        field.value = option.value;
        close();
        field.dispatchEvent(new Event('change', { bubbles: true }));
    }
    function mark(at) {
        open.at = at;
        Array.from(open.list.querySelectorAll('[role=option]')).forEach(function (li, i) {
            li.setAttribute('aria-selected', String(i === at));
            if (i === at) { li.scrollIntoView({ block: 'nearest' }); open.input.setAttribute('aria-activedescendant', li.id); }
        });
        if (at < 0) open.input.removeAttribute('aria-activedescendant');
    }
    function place() {
        const box = open.input.getBoundingClientRect(), below = window.innerHeight - box.bottom - 8, above = box.top - 8;
        open.list.style.left = box.left + 'px';
        open.list.style.minWidth = box.width + 'px';
        open.list.style.maxHeight = Math.min(280, Math.max(below, above)) + 'px';
        if (below >= Math.min(open.list.scrollHeight, 280) || below >= above) { open.list.style.top = box.bottom + 2 + 'px'; open.list.style.bottom = ''; }
        else { open.list.style.top = ''; open.list.style.bottom = window.innerHeight - box.top + 2 + 'px'; }
    }
    function note(text) { const li = document.createElement('li'); li.className = 'note'; li.textContent = text; open.list.appendChild(li); }
    function item(i, option, more) {
        const li = document.createElement('li');
        li.id = open.list.id + '-' + i;
        li.setAttribute('role', 'option');
        li.textContent = option.textContent.trim();
        if (more) li.appendChild(document.createElement('small')).textContent = more;
        li.addEventListener('mousedown', function (e) { e.preventDefault(); choose(option); });
        open.list.appendChild(li);
    }
    function fill(typed) {
        if (!open.select) { askServer(typed); return; }
        const all = Array.from(open.select.options).filter(function (o) { return o.value; });
        const asked = words(typed), first = (open.select.dataset.suggested || '').split(',').filter(Boolean);
        const rank = function (o) { const i = first.indexOf(o.value); return i < 0 ? first.length : i; };
        open.options = all.filter(function (o) { const text = o.textContent.toLowerCase(); return asked.every(function (w) { return text.includes(w); }); })
            .sort(function (a, b) { return rank(a) - rank(b); });
        open.list.replaceChildren();
        open.options.forEach(function (o, i) {
            if (!asked.length && first.length && i === 0) note('Closest to the bill');
            if (!asked.length && first.length && i === first.length) note('All products');
            item(i, o);
        });
        if (!open.options.length) note('Nothing found. Use "+ New" to add it.');
        mark(!open.options.length ? -1 : asked.length ? 0 : Math.max(0, open.options.findIndex(function (o) { return o.selected; })));      // Enter keeps what is chosen
        place();
    }
    const codes = (url, text) => fetch(url + '?q=' + encodeURIComponent(text), { headers: { 'Accept': 'application/json' } }).then(function (r) { if (!r.ok) throw new Error(r.status); return r.json(); });
    const short = (s) => s.length > 150 ? s.slice(0, 149) + '…' : s;
    function askServer(typed) {
        const input = open.input, from = typed.trim() ? null : document.getElementById(input.dataset.searchFrom), text = typed.trim() || (from ? from.value.trim() : ''), mine = ++asked;
        const draw = function (found, said) {
            if (!open || open.input !== input || mine !== asked) return;
            open.list.replaceChildren();
            open.options = found.map(function (c) { return { value: c.code, textContent: c.code + '  ' + short(c.text) }; });
            if (said) note(said);
            open.options.forEach(function (o, i) { item(i, o, short(found[i].under)); });
            mark(found.length && typed.trim() && !/^[\d\s.]+$/.test(typed) ? 0 : -1);      // typed digits stay as they are on Enter
            place();
        };
        open.options = [];      // Enter must not take a code of the question before
        open.at = -1;
        if (!open.list.children.length) { note('Searching…'); place(); }
        if (!text) { draw([], 'Type a code, or what it is in English: soya oil'); return; }
        codes(input.dataset.searchUrl, text).then(function (found) { draw(found, !found.length ? (/^[\d\s.]+$/.test(text) ? 'Not in the official list.' : 'Nothing found. Try another English word.') : from ? 'Closest to the name' : ''); })
            .catch(function () { draw([], 'The list cannot be read now. You can type the code.'); });
    }
    /** What the code stands for, or that the official list does not have it. */
    function tell(input) {
        const field = document.getElementById(input.dataset.searchTells), code = input.value.replace(/[\s.]/g, '');
        if (!field) return;
        if (field.dataset.usual === undefined) field.dataset.usual = field.textContent;
        const say = function (text, warn) { if (input.value.replace(/[\s.]/g, '') !== code) return; field.textContent = text; field.classList.toggle('text-danger', !!warn); };
        if (/^\d+$/.test(code) && code !== input.value) input.value = code;      // "1507 90 10"
        if (!code) say(field.dataset.usual);
        else if (!/^\d{4}(\d{2}){0,2}$/.test(code)) say(/^\d+$/.test(code) ? `A code has 4, 6 or 8 digits, this one has ${code.length}.` : 'Pick a code from the list.', true);
        else codes(input.dataset.searchUrl, code).then(function (found) {
            const hit = found.find(function (c) { return c.code === code; });
            say(hit ? short((hit.under ? hit.under + ': ' : '') + hit.text) : `${code} is not in the official list. Check the digits; it can still be saved.`, !hit);
        }).catch(function () { say(field.dataset.usual); });
    }
    function start(select, input) {
        if (open && open.input === input) return;
        close();
        const list = document.createElement('ul');
        list.className = 'search-list';
        list.id = input.id + '-list';
        list.setAttribute('role', 'listbox');
        list.addEventListener('mousedown', function (e) { e.preventDefault(); });      // keeps the cursor in the field
        document.body.appendChild(list);
        open = { select: select, input: input, list: list, options: [], at: -1 };
        input.setAttribute('aria-expanded', 'true');
        input.setAttribute('aria-controls', list.id);
        fill(select ? '' : input.value);
    }

    function listen(select, input) {
        input.addEventListener('focus', function () { start(select, input); input.select(); });
        // opening selects the text, so the browser must not put its cursor there as well
        input.addEventListener('mousedown', function (e) { if (open && open.input === input) return; e.preventDefault(); input.focus(); start(select, input); input.select(); });
        input.addEventListener('input', function (e) { e.stopPropagation(); start(select, input); fill(input.value); });
        input.addEventListener('blur', close);
        input.addEventListener('keydown', function (e) {
            if (e.key === 'ArrowDown' || e.key === 'ArrowUp') {
                e.preventDefault();
                if (!open) { start(select, input); return; }
                const count = open.options.length;
                if (count) mark((open.at + (e.key === 'ArrowDown' ? 1 : count - 1)) % count);
            } else if (e.key === 'Enter' && open) {
                e.preventDefault();
                if (open.at >= 0) choose(open.options[open.at]); else if (!select) close();
            } else if (e.key === 'Escape' && open) { e.preventDefault(); close(); }
        });
    }

    document.querySelectorAll('select[data-search]').forEach(function (select, n) {
        const input = document.createElement('input'), box = document.createElement('div');
        box.className = 'search-select';
        input.type = 'text';
        input.id = 'search-select-' + n;
        input.className = 'form-control form-control-sm';
        input.autocomplete = 'off';
        input.placeholder = select.dataset.search;
        input.setAttribute('role', 'combobox');
        input.setAttribute('aria-expanded', 'false');
        input.setAttribute('aria-label', select.getAttribute('aria-label') || select.dataset.search);
        select.parentNode.insertBefore(box, select);
        box.append(select, input);
        select.tabIndex = -1;
        select.addEventListener('focus', function () { input.focus(); });      // the browser points here when nothing is chosen
        select.addEventListener('change', function () { show(select, input); });
        show(select, input);

        listen(select, input);
    });
    document.querySelectorAll('input[data-search-url]').forEach(function (input) {
        input.autocomplete = 'off';
        input.setAttribute('role', 'combobox');
        input.setAttribute('aria-expanded', 'false');
        listen(null, input);
        ['change', 'blur'].forEach(function (when) { input.addEventListener(when, function () { tell(input); }); });
        if (input.value) tell(input); else codes(input.dataset.searchUrl, '0').catch(function () {});      // the first question loads the list, have it ready
    });
    window.addEventListener('resize', close);
    window.addEventListener('scroll', function (e) { if (open && !open.list.contains(e.target)) place(); }, true);
})();

/* Makes every <select data-search="hint"> searchable: type part of the name, in any order. The select stays and is what the form sends.
   data-suggested="3,7" puts these options first while nothing is typed. */
(function () {
    let open = null;      // { select, input, list, options, at }

    const words = (s) => s.toLowerCase().split(/[^\p{L}\d]+/u).filter(Boolean);

    function close() {
        if (!open) return;
        open.list.remove();
        open.input.setAttribute('aria-expanded', 'false');
        show(open.select, open.input);
        if (document.activeElement === open.input) open.input.select();      // typing starts a new search
        open = null;
    }
    function show(select, input) {
        const chosen = select.selectedOptions[0];
        input.value = chosen && chosen.value ? chosen.textContent.trim() : '';
    }
    function choose(option) {
        const select = open.select;
        select.value = option.value;
        close();
        select.dispatchEvent(new Event('change', { bubbles: true }));
    }
    function mark(at) {
        open.at = at;
        Array.from(open.list.querySelectorAll('[role=option]')).forEach(function (li, i) {
            li.setAttribute('aria-selected', String(i === at));
            if (i === at) { li.scrollIntoView({ block: 'nearest' }); open.input.setAttribute('aria-activedescendant', li.id); }
        });
    }
    function place() {
        const box = open.input.getBoundingClientRect(), below = window.innerHeight - box.bottom - 8, above = box.top - 8;
        open.list.style.left = box.left + 'px';
        open.list.style.minWidth = box.width + 'px';
        open.list.style.maxHeight = Math.min(280, Math.max(below, above)) + 'px';
        if (below >= Math.min(open.list.scrollHeight, 280) || below >= above) { open.list.style.top = box.bottom + 2 + 'px'; open.list.style.bottom = ''; }
        else { open.list.style.top = ''; open.list.style.bottom = window.innerHeight - box.top + 2 + 'px'; }
    }
    function fill(typed) {
        const all = Array.from(open.select.options).filter(function (o) { return o.value; });
        const asked = words(typed), first = (open.select.dataset.suggested || '').split(',').filter(Boolean);
        const rank = function (o) { const i = first.indexOf(o.value); return i < 0 ? first.length : i; };
        open.options = all.filter(function (o) { const text = o.textContent.toLowerCase(); return asked.every(function (w) { return text.includes(w); }); })
            .sort(function (a, b) { return rank(a) - rank(b); });
        open.list.replaceChildren();
        const note = function (text) { const li = document.createElement('li'); li.className = 'note'; li.textContent = text; open.list.appendChild(li); };
        open.options.forEach(function (o, i) {
            if (!asked.length && first.length && i === 0) note('Closest to the bill');
            if (!asked.length && first.length && i === first.length) note('All products');
            const li = document.createElement('li');
            li.id = open.list.id + '-' + i;
            li.setAttribute('role', 'option');
            li.textContent = o.textContent.trim();
            li.addEventListener('mousedown', function (e) { e.preventDefault(); choose(o); });
            open.list.appendChild(li);
        });
        if (!open.options.length) note('Nothing found. Use "+ New" to add it.');
        mark(!open.options.length ? -1 : asked.length ? 0 : Math.max(0, open.options.findIndex(function (o) { return o.selected; })));      // Enter keeps what is chosen
        place();
    }
    function start(select, input) {
        if (open && open.select === select) return;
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
        fill('');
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

        input.addEventListener('focus', function () { start(select, input); input.select(); });
        // opening selects the text, so the browser must not put its cursor there as well
        input.addEventListener('mousedown', function (e) { if (open && open.select === select) return; e.preventDefault(); input.focus(); start(select, input); input.select(); });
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
                if (open.at >= 0) choose(open.options[open.at]);
            } else if (e.key === 'Escape' && open) { e.preventDefault(); close(); }
        });
    });
    window.addEventListener('resize', close);
    window.addEventListener('scroll', function (e) { if (open && !open.list.contains(e.target)) place(); }, true);
})();

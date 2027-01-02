(function () {
    const rows = Array.from(document.querySelectorAll('.bill-line'));
    const lineAmountEl = document.getElementById('lineAmount');
    const gstBlock = document.getElementById('gstBlock');
    const gstAmountEl = document.getElementById('gstAmount');
    const lineTotalEl = document.getElementById('lineTotal');
    const reconDiffEl = document.getElementById('reconDiff');
    const billTotalEl = document.getElementById('billTotal');
    const reconPanel = document.getElementById('reconPanel');
    let addingTo = null;   // the line whose "+ New" was clicked

    function toNum(v) { const n = parseFloat(v); return isFinite(n) ? n : 0; }
    function rate(v) { const n = parseFloat(v); return isFinite(n) ? n : null; }
    const part = (row, name) => row.querySelector('.line-' + name);

    // the same tables as on the server (UnitOfMeasure.groovy)
    const KINDS = window.billUnits.kinds, SPELLINGS = window.billUnits.spellings;
    const unitKey = function (u) {
        const key = SPELLINGS[(u || '').toLowerCase().replace(/[^a-z]/g, '')] || (u || '').replace(/[^\p{L}]/gu, '').toUpperCase();
        return ['PCS', 'NOS', 'UNIT'].includes(key) ? 'PCS' : key;
    };
    const sameUnit = (a, b) => unitKey(a) === unitKey(b);
    /** 1000 from MT to KG; null when they are the same or do not turn into each other. */
    function unitFactor(from, to) {
        const a = unitKey(from), b = unitKey(to), kind = KINDS.find(function (k) { return k[a] && k[b]; });
        return a === b || !kind ? null : kind[a] / kind[b];
    }
    const FIGURES = ['qty', 'rate', 'discount'];
    /** The same line in another unit. The books keep 2 decimals: the rate goes up, and the difference goes off as discount, so that the amount stays. */
    function figuresIn(line, unit) {
        const factor = unitFactor(line.unit, unit) || 1, gross = line.qty * line.rate;
        const qty = Math.round(+(line.qty * factor * 100).toFixed(4)) / 100 || line.qty * factor;
        const rateNow = Math.ceil(+(+(gross / qty).toFixed(6) * 100).toFixed(4)) / 100;
        return { qty: qty, rate: rateNow, discount: +(line.discount + qty * rateNow - gross).toFixed(2) };
    }
    /** Turns the figures into the unit of the product: 34.98 MT into 34,980 KG. */
    function inOurUnit(row) {
        const field = part(row, 'in-unit'), product = part(row, 'product').selectedOptions[0], ours = product && product.value ? product.dataset.unit : '';
        const bill = { qty: toNum(row.dataset.qty), rate: toNum(row.dataset.rate), discount: toNum(row.dataset.discount), unit: row.dataset.unit || '' };
        const typed = { unit: field.value || bill.unit };
        FIGURES.forEach(function (n) { typed[n] = toNum(part(row, n).value); });
        const same = (a, b) => FIGURES.every(function (n) { return Math.abs(a[n] - b[n]) < 0.000001; });
        // from the figures of the bill as long as nobody typed others, so that nothing is rounded twice
        const read = bill.qty && bill.rate && (same(typed, bill) || same(typed, figuresIn(bill, typed.unit)));
        if (!read) return;      // typed by hand: nobody knows in which unit, so the line asks
        const unit = unitFactor(bill.unit, ours) ? ours : bill.unit, now = figuresIn(bill, unit);
        FIGURES.forEach(function (n) { if (toNum(part(row, n).value) !== now[n]) part(row, n).value = plain(now[n], 4); });
        field.value = unit;
    }
    const plain = (n, decimals) => String(+n.toFixed(decimals));
    const letters = (s) => (s || '').toLowerCase().replace(/[^a-z0-9]/g, '');

    function recon() {
        let taxable = 0, gst = 0;
        rows.forEach(function (row) {
            const taken = part(row, 'take').checked;
            const worth = Math.round(toNum(part(row, 'qty').value) * toNum(part(row, 'rate').value) * 100 + 1e-6) / 100 - toNum(part(row, 'discount').value);
            const select = part(row, 'product');
            const ours = rate(select.selectedOptions[0] && select.selectedOptions[0].getAttribute('data-gst'));
            const onBill = rate(part(row, 'gst').value);
            part(row, 'worth').textContent = worth.toFixed(2);
            [select, part(row, 'qty'), part(row, 'rate')].forEach(function (input) { input.required = taken; });
            // a line that is left out must not stop the others, whatever was read
            [part(row, 'qty'), part(row, 'rate')].forEach(function (input) { input.step = taken ? '0.01' : 'any'; input.min = taken ? '0.01' : ''; });
            const printed = rate(row.dataset.taxable);
            const fits = printed === null || Math.round(Math.abs(worth - printed) * 10000) <= 10000;   // one rupee, as on the server
            const product = select.selectedOptions[0], ourUnit = product && product.dataset.unit;
            const inUnit = part(row, 'in-unit').value, billSays = `the bill says ${row.dataset.qty} ${row.dataset.unit || ''}`.trim();
            const otherUnit = inUnit && select.value && !sameUnit(inUnit, ourUnit);
            const converted = row.dataset.qty && (inUnit && !sameUnit(inUnit, row.dataset.unit) || Math.abs(toNum(part(row, 'qty').value) - toNum(row.dataset.qty)) > 0.000001);
            part(row, 'unit').textContent = otherUnit ? `The bill counts in ${inUnit}, your stock in ${ourUnit}. Enter it in ${ourUnit}.` : converted ? `${inUnit} (${billSays})` : inUnit || (select.value && row.dataset.qty ? `${ourUnit} (no unit on the bill)` : '');
            part(row, 'unit').classList.toggle('text-danger', !!otherUnit);
            const renamed = select.value && row.dataset.name && letters(product.dataset.name) !== letters(row.dataset.name);
            part(row, 'name-differs').style.display = renamed ? '' : 'none';
            part(row, 'name-differs').textContent = renamed ? `The bill says "${row.dataset.name}". Another product? Click the name to search.` : '';
            const unsure = !fits || otherUnit || row.dataset.ask, said = row.querySelector('.line-right input').checked;
            part(row, 'right').classList.toggle('d-none', !unsure);
            row.classList.toggle('table-warning', taken && !!(!select.value || (unsure && !said)));
            const differs = ours !== null && onBill !== null && Math.abs(ours - onBill) > 0.01;
            part(row, 'gst-differs').style.display = differs ? '' : 'none';
            part(row, 'gst-differs').textContent = differs ? `The bill has ${onBill}% GST, this product ${ours}%. Is it the right product?` : '';
            if (!taken) return;
            taxable += worth;
            gst += Math.round(worth * (ours !== null ? ours : (onBill || 0)) + 1e-6) / 100;   // per line, as it is saved
        });
        const total = taxable + gst;
        document.getElementById('paidAmountInput').max = total.toFixed(2);
        lineAmountEl.textContent = taxable.toFixed(2);
        gstAmountEl.textContent = gst.toFixed(2);
        lineTotalEl.textContent = total.toFixed(2);
        gstBlock.style.display = gst > 0 ? '' : 'none';

        const billTotal = toNum(billTotalEl.value);
        if (reconDiffEl) reconDiffEl.textContent = (total - billTotal).toFixed(2);
        reconPanel.classList.remove('alert-info', 'alert-success', 'alert-warning');
        if (billTotal <= 0 || total === 0) reconPanel.classList.add('alert-info');
        else reconPanel.classList.add(Math.abs(total - billTotal) <= 1 ? 'alert-success' : 'alert-warning');
    }

    // "+ New": open modal, prefill from that line, create via AJAX.
    const apName = document.getElementById('apName');
    const apUnit = document.getElementById('apUnit');
    const apHsn = document.getElementById('apHsn');
    const apGst = document.getElementById('apGst');
    const apError = document.getElementById('apError');
    const apSubmit = document.getElementById('apSubmit');
    const addProductModalEl = document.getElementById('addProductModal');
    // ponytail: lazy-init — layout loads bootstrap.bundle.min.js after this script,
    // so `bootstrap` is undefined at parse time. Resolve on first user click.
    function getAddProductModal() {
        if (!addProductModalEl || typeof bootstrap === 'undefined') return null;
        return bootstrap.Modal.getOrCreateInstance(addProductModalEl);
    }

    rows.forEach(function (row) {
        part(row, 'add-product').addEventListener('click', function () {
            const modal = getAddProductModal();
            if (!modal) { alert('UI not ready yet — please retry in a moment.'); return; }
            addingTo = part(row, 'product');
            apError.style.display = 'none';
            apError.textContent = '';
            apName.value = part(row, 'name').textContent.trim();
            apUnit.value = row.dataset.unit || 'KG';
            apHsn.value = part(row, 'hsn') ? part(row, 'hsn').textContent.trim() : '';
            apHsn.dispatchEvent(new Event('change'));      // tells what the code stands for
            apGst.value = part(row, 'gst').value || '';
            modal.show();
            setTimeout(function () { apName.focus(); }, 200);
        });
    });

    if (apSubmit) {
        apSubmit.addEventListener('click', async function () {
            apError.style.display = 'none';
            const name = (apName.value || '').trim();
            const unit = (apUnit.value || '').trim();
            if (!name) { apError.textContent = 'Name is required'; apError.style.display = ''; apName.focus(); return; }
            if (!unit) { apError.textContent = 'Unit is required'; apError.style.display = ''; apUnit.focus(); return; }
            apSubmit.disabled = true;
            try {
                const res = await fetch('/products/api', {
                    method: 'POST',
                    headers: { 'Content-Type': 'application/json', 'Accept': 'application/json' },
                    body: JSON.stringify({
                        name: name,
                        unit: unit,
                        hsnCode: (apHsn.value || '').trim(),
                        gstRate: (apGst.value || '').trim()
                    })
                });
                const data = await res.json();
                if (!res.ok || data.error) {
                    apError.textContent = data.error || ('HTTP ' + res.status);
                    apError.style.display = '';
                    return;
                }
                // Every line can use the new product; the line it was made for gets it at once.
                const opt = document.createElement('option');
                opt.value = data.id;
                opt.setAttribute('data-gst', data.gstRate == null ? '' : data.gstRate);
                opt.setAttribute('data-unit', data.unit);
                opt.setAttribute('data-name', data.name);
                let label = data.name + ' (' + data.unit;
                if (data.hsnCode) label += ', HSN ' + data.hsnCode;
                if (data.gstRate != null && data.gstRate !== '') label += ', ' + data.gstRate + '% GST';
                label += ')';
                opt.textContent = label;
                rows.forEach(function (row) { part(row, 'product').appendChild(opt.cloneNode(true)); });
                addingTo.value = data.id;
                addingTo.dispatchEvent(new Event('change', { bubbles: true }));
                const modal = getAddProductModal();
                if (modal) modal.hide();
            } catch (e) {
                apError.textContent = 'Network error: ' + e.message;
                apError.style.display = '';
            } finally {
                apSubmit.disabled = false;
            }
        });
    }

    // Submit-time guard: if new party is required, ensure checkbox is ticked (HTML5 required also enforces).
    document.getElementById('commitForm').addEventListener('submit', function (e) {
        const chk = document.getElementById('confirmNewParty');
        if (chk && !chk.checked) {
            e.preventDefault();
            alert("You must tick 'Yes, create this party' before saving.");
            chk.focus();
        }
    });

    rows.forEach(function (row) {
        // "These figures are right" was said about the figures before
        [part(row, 'qty'), part(row, 'rate'), part(row, 'discount')].forEach(function (input) { input.addEventListener('input', function () {
            row.querySelector('.line-right input').checked = false;
        }); });
        part(row, 'product').addEventListener('change', function () { inOurUnit(row); });
        inOurUnit(row);
        row.addEventListener('input', recon); row.addEventListener('change', recon);
    });
    // spare lines wait hidden at the end, for goods that were not read
    const addLine = document.getElementById('addLine'), spare = () => rows.find(function (row) { return row.hidden; });
    addLine.addEventListener('click', function () {
        const row = spare();
        row.hidden = false;
        part(row, 'take').checked = true;
        addLine.hidden = !spare();
        recon();
        part(row, 'qty').focus();
    });
    addLine.hidden = !spare();
    recon();
})();

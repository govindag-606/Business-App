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

    function recon() {
        let taxable = 0, gst = 0;
        rows.forEach(function (row) {
            const taken = part(row, 'take').checked;
            const worth = toNum(part(row, 'qty').value) * toNum(part(row, 'rate').value);
            const select = part(row, 'product');
            const ours = rate(select.selectedOptions[0] && select.selectedOptions[0].getAttribute('data-gst'));
            const onBill = rate(part(row, 'gst').value);
            part(row, 'worth').textContent = worth.toFixed(2);
            [select, part(row, 'qty'), part(row, 'rate')].forEach(function (input) { input.required = taken; });
            // a line that is left out must not stop the others, whatever was read
            [part(row, 'qty'), part(row, 'rate')].forEach(function (input) { input.step = taken ? '0.01' : 'any'; input.min = taken ? '0.01' : ''; });
            const printed = rate(row.dataset.taxable);
            const fits = printed === null || Math.round(Math.abs(worth - printed) * 10000) <= 10000;   // one rupee, as on the server
            if (part(row, 'right')) part(row, 'right').classList.toggle('d-none', fits);
            row.classList.toggle('table-warning', taken && (!select.value || !fits));
            const differs = ours !== null && onBill !== null && Math.abs(ours - onBill) > 0.01;
            part(row, 'gst-differs').style.display = differs ? '' : 'none';
            part(row, 'gst-differs').textContent = differs ? `The bill has ${onBill}% GST, this product ${ours}%. Is it the right product?` : '';
            if (!taken) return;
            taxable += worth;
            gst += worth * (ours !== null ? ours : (onBill || 0)) / 100;
        });
        const total = taxable + gst;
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
            apUnit.value = 'KG';
            apHsn.value = part(row, 'hsn').value.trim();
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
                let label = data.name + ' (' + data.unit;
                if (data.hsnCode) label += ', HSN ' + data.hsnCode;
                if (data.gstRate != null && data.gstRate !== '') label += ', ' + data.gstRate + '% GST';
                label += ')';
                opt.textContent = label;
                rows.forEach(function (row) { part(row, 'product').appendChild(opt.cloneNode(true)); });
                addingTo.value = data.id;
                recon();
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
        [part(row, 'qty'), part(row, 'rate')].forEach(function (input) { input.addEventListener('input', function () {
            const right = row.querySelector('.line-right input');
            if (right) right.checked = false;
        }); });
        row.addEventListener('input', recon); row.addEventListener('change', recon);
    });
    recon();
})();

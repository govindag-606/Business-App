(function () {
    const productSelect = document.getElementById('productSelect');
    const qtyInput = document.getElementById('qtyInput');
    const rateInput = document.getElementById('rateInput');
    const productNameEditable = document.getElementById('productNameEditable');
    const productNameHidden = document.getElementById('productNameInput');
    const lineDescInput = document.getElementById('lineDescInput');
    const extractedGstInput = document.getElementById('extractedGstInput');
    const addProductBtn = document.getElementById('addProductBtn');

    const lineAmountEl = document.getElementById('lineAmount');
    const gstBlock = document.getElementById('gstBlock');
    const gstShownEl = document.getElementById('gstShown');
    const gstAmountEl = document.getElementById('gstAmount');
    const lineTotalEl = document.getElementById('lineTotal');
    const reconDiffEl = document.getElementById('reconDiff');
    const billTotalEl = document.getElementById('billTotal');
    const reconPanel = document.getElementById('reconPanel');
    const gstMismatchEl = document.getElementById('gstMismatch');

    // Also mirror product name into the hidden field on every keystroke (form submit picks it up).
    if (productNameEditable && productNameHidden) {
        productNameEditable.addEventListener('input', function () {
            productNameHidden.value = productNameEditable.value || '';
        });
        productNameHidden.value = productNameEditable.value || '';
    }

    function toNum(v) { const n = parseFloat(v); return isFinite(n) ? n : 0; }

    function currentProductGst() {
        const opt = productSelect.options[productSelect.selectedIndex];
        if (!opt) return null;
        const g = opt.getAttribute('data-gst');
        return (g === null || g === '' || g === 'null') ? null : parseFloat(g);
    }
    function currentBillGst() {
        if (!extractedGstInput || extractedGstInput.value === '') return null;
        const n = parseFloat(extractedGstInput.value);
        return isFinite(n) ? n : null;
    }

    function recon() {
        const qty = toNum(qtyInput.value);
        const rate = toNum(rateInput.value);
        const taxable = qty * rate;
        lineAmountEl.textContent = taxable.toFixed(2);

        const productGst = currentProductGst();
        const billGst = currentBillGst();
        const gstUsed = (productGst !== null) ? productGst : billGst;

        let total = taxable;
        if (gstUsed !== null && gstUsed > 0) {
            const gst = taxable * (gstUsed / 100);
            total = taxable + gst;
            gstShownEl.textContent = gstUsed;
            gstAmountEl.textContent = gst.toFixed(2);
            lineTotalEl.textContent = total.toFixed(2);
            gstBlock.style.display = '';
        } else {
            gstBlock.style.display = 'none';
        }

        if (gstMismatchEl) {
            if (productGst !== null && billGst !== null && Math.abs(productGst - billGst) > 0.01) {
                gstMismatchEl.style.display = '';
                gstMismatchEl.textContent =
                    `⚠️ Bill's GST = ${billGst}% but selected product's GST = ${productGst}%. Verify you picked the right product.`;
            } else {
                gstMismatchEl.style.display = 'none';
            }
        }

        if (reconDiffEl && billTotalEl) {
            const billTotal = toNum(billTotalEl.value);
            const diff = total - billTotal;
            reconDiffEl.textContent = diff.toFixed(2);
            reconPanel.classList.remove('alert-info', 'alert-success', 'alert-warning');
            if (billTotal > 0) {
                const tolerance = Math.max(1, billTotal * 0.01);
                if (Math.abs(diff) <= tolerance) reconPanel.classList.add('alert-success');
                else if (total === 0) reconPanel.classList.add('alert-info');
                else reconPanel.classList.add('alert-warning');
            } else {
                reconPanel.classList.add('alert-info');
            }
        }
    }

    // Line picker: fills product/qty/rate/desc/gst/name from that line.
    document.querySelectorAll('.line-picker').forEach(function (r) {
        r.addEventListener('change', function () {
            const pid = r.getAttribute('data-product-id');
            const q = r.getAttribute('data-qty');
            const rt = r.getAttribute('data-rate');
            const g = r.closest('tr').querySelector('.line-gst').value;
            const d = r.getAttribute('data-desc');
            // The row's product name is in the row's first data-cell; use dataset if we had it, else fallback.
            // Simpler: read the row's Description column (first td after the checkbox td), take its .div text.
            const nameCell = r.closest('tr').querySelector('td:nth-child(3) > div');
            const name = nameCell ? nameCell.textContent.trim() : '';
            if (pid && pid !== 'null') productSelect.value = pid; else productSelect.value = '';
            if (q && q !== 'null') qtyInput.value = q;
            if (rt && rt !== 'null') rateInput.value = rt;
            if (extractedGstInput) extractedGstInput.value = g;
            if (lineDescInput) lineDescInput.value = (d && d !== 'null') ? d : '';
            if (productNameEditable) productNameEditable.value = name;
            if (productNameHidden) productNameHidden.value = name;
            recon();
        });
    });

    // "+ Add product": open modal, prefill from current form + picked line, create via AJAX.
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

    function pickedHsn() {
        const picked = document.querySelector('.line-picker:checked');
        if (!picked) return '';
        const input = picked.closest('tr').querySelector('.line-hsn');
        return input ? input.value.trim() : '';
    }

    if (addProductBtn && addProductModalEl) {
        addProductBtn.addEventListener('click', function () {
            const modal = getAddProductModal();
            if (!modal) { alert('UI not ready yet — please retry in a moment.'); return; }
            apError.style.display = 'none';
            apError.textContent = '';
            apName.value = productNameEditable ? (productNameEditable.value || '') : '';
            apUnit.value = 'KG';
            apHsn.value = pickedHsn();
            apGst.value = extractedGstInput ? (extractedGstInput.value || '') : '';
            modal.show();
            setTimeout(function () { apName.focus(); }, 200);
        });
    }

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
                // Append option to the select, mark selected, refresh recon.
                const opt = document.createElement('option');
                opt.value = data.id;
                opt.setAttribute('data-gst', data.gstRate == null ? '' : data.gstRate);
                let label = data.name + ' (' + data.unit;
                if (data.hsnCode) label += ', HSN ' + data.hsnCode;
                if (data.gstRate != null && data.gstRate !== '') label += ', ' + data.gstRate + '% GST';
                label += ')';
                opt.textContent = label;
                productSelect.appendChild(opt);
                productSelect.value = data.id;
                productSelect.dispatchEvent(new Event('change'));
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

    qtyInput.addEventListener('input', recon);
    rateInput.addEventListener('input', recon);
    productSelect.addEventListener('change', recon);
    // The picked row's GST% and the "Bill's GST %" field are the same value; keep them in step.
    document.querySelectorAll('.line-gst').forEach(function (input) {
        input.addEventListener('input', function () {
            if (extractedGstInput && input.closest('tr').querySelector('.line-picker').checked) {
                extractedGstInput.value = input.value;
                recon();
            }
        });
    });
    if (extractedGstInput) extractedGstInput.addEventListener('input', function () {
        const picked = document.querySelector('.line-picker:checked');
        if (picked) picked.closest('tr').querySelector('.line-gst').value = extractedGstInput.value;
        recon();
    });
    recon();
})();

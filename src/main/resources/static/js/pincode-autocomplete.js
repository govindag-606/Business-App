let pincodeDatabase = [];

fetch('/static/pincodes.json')
  .then(response => response.json())
  .then(data => {
    pincodeDatabase = data;
    initPincodeAutocomplete();
  })
  .catch(error => console.error('Failed to load pincode data:', error));

function initPincodeAutocomplete() {
  const pincodeInputs = document.querySelectorAll('[data-pincode]');

  pincodeInputs.forEach(input => {
    const inputGroup = input.closest('.input-group');

    input.addEventListener('input', function() {
      const value = this.value.trim();

      if (value.length >= 3) {
        const matches = pincodeDatabase.filter(p => p.pincode.startsWith(value));
        showSuggestions(this, matches);
      } else {
        hideSuggestions(this);
      }
    });

    input.addEventListener('blur', function() {
      setTimeout(() => hideSuggestions(this), 200);
    });
  });
}

function showSuggestions(input, matches) {
  let dropdown = document.getElementById('pincode-dropdown-' + input.id);

  if (!dropdown) {
    dropdown = document.createElement('div');
    dropdown.id = 'pincode-dropdown-' + input.id;
    dropdown.className = 'pincode-dropdown';
    input.parentNode.insertBefore(dropdown, input.nextSibling);
  }

  if (matches.length === 0) {
    dropdown.innerHTML = '<div class="pincode-item disabled">No pincodes found</div>';
    dropdown.style.display = 'block';
    return;
  }

  dropdown.innerHTML = matches
    .slice(0, 10)
    .map(p => `
      <div class="pincode-item" data-pincode="${p.pincode}" data-city="${p.city}" data-state="${p.state}" data-state-code="${p.stateCode}">
        <strong>${p.pincode}</strong> — ${p.city}, ${p.state}
      </div>
    `)
    .join('');

  dropdown.style.display = 'block';

  dropdown.querySelectorAll('.pincode-item').forEach(item => {
    item.addEventListener('click', function() {
      selectPincode(input, this.dataset.pincode, this.dataset.city, this.dataset.state, this.dataset.stateCode);
    });
  });
}

function selectPincode(input, pincode, city, state, stateCode) {
  input.value = pincode;
  hideSuggestions(input);

  const addressBlock = input.closest('[data-address-block]');
  const form = input.closest('form');

  if (addressBlock) {
    const addressArea = addressBlock.querySelector('[data-addr-text]');
    if (addressArea && addressArea.value) {
      const addr = addressArea.value.trim();
      if (!addr.includes(city)) {
        addressArea.value = addr + ', ' + city;
      }
    }

    const stateInput = addressBlock.querySelector('[name="state"]');
    if (stateInput) stateInput.value = state;

    const stateCodeInput = addressBlock.querySelector('[name="stateCode"]');
    if (stateCodeInput) stateCodeInput.value = stateCode;
  }
}

function hideSuggestions(input) {
  const dropdown = document.getElementById('pincode-dropdown-' + input.id);
  if (dropdown) {
    dropdown.style.display = 'none';
  }
}

if (document.readyState === 'loading') {
  document.addEventListener('DOMContentLoaded', initPincodeAutocomplete);
}

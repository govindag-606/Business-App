/**
 * Reconciliation UI event handlers.
 * Detaches event logic from HTML for testability and maintainability.
 */

document.addEventListener('DOMContentLoaded', function() {
    // Handle payment selection in match modal
    document.querySelectorAll('[data-match-payment]').forEach(button => {
        button.addEventListener('click', function(e) {
            e.preventDefault();
            const recId = this.getAttribute('data-rec-id');
            const paymentId = this.getAttribute('data-payment-id');
            const form = document.getElementById(`matchForm_${recId}`);

            if (form) {
                form.action = `/reconciliation/${recId}/match?paymentId=${paymentId}`;
                form.submit();
            }
        });
    });

    // Handle ambiguous reconciliation modal
    document.querySelectorAll('[data-ambiguous-modal]').forEach(button => {
        button.addEventListener('click', function(e) {
            e.preventDefault();
            const recId = this.getAttribute('data-rec-id');
            const modal = document.getElementById(`ambiguousModal_${recId}`);
            if (modal) {
                const bsModal = new bootstrap.Modal(modal);
                bsModal.show();
            }
        });
    });

    // Form submissions within modals
    document.querySelectorAll('form[data-modal-action]').forEach(form => {
        form.addEventListener('submit', function(e) {
            // Bootstrap modal will dismiss automatically
            // Form submits normally after that
        });
    });
});

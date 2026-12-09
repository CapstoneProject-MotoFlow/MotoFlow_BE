package fu.hl.g64.motorflow.tax.controller;

/** Who may use the household tax rules: Admin sets them, Owner only views them; Branch Managers and Staff neither. */
final class TaxRuleAccess {

    static final String VIEW = "hasAnyRole('ADMIN', 'OWNER')";
    static final String EDIT = "hasRole('ADMIN')";

    private TaxRuleAccess() {
    }
}

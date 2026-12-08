package fu.hl.g64.motorflow.common.config;

import jakarta.validation.constraints.NotNull;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.time.LocalDate;

/**
 * Settings under motoflow.household.* (see application.properties): the business is one household business (HKD),
 * so it has one tax code for all its stores; each store only has its own business location code.
 */
@Validated
@ConfigurationProperties("motoflow.household")
public record HouseholdProperties(
        /* HKD item 1: printed as the seller's tax code; null while HKD_TAX_CODE is not set. */
        String taxCode,
        /*
         * From this day on, goods receipts confirmed without the supplier's invoice are listed (HKD item 5) and
         * completed orders are listed and batched for the e-invoice export (PM 08/12).
         */
        @NotNull LocalDate invoiceRequiredFrom) {

    public HouseholdProperties {
        taxCode = taxCode == null || taxCode.isBlank() ? null : taxCode.trim();
    }
}

/**
 * CMP-06 erp-adapter: executes ERP commands (QUE-01) idempotently with {@code Idempotency-Key = commandId} and reports
 * outcomes to the {@link dev.syncbridge.erp.port.CommandOutcomeListener} that owns the command type. Owns no tables;
 * failures go to ENT-13 through {@code messaging}. May depend on {@code platform} and {@code messaging} only.
 */
@NullMarked
package dev.syncbridge.erp;

import org.jspecify.annotations.NullMarked;

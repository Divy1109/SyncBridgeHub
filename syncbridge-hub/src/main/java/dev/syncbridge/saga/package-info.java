/**
 * CMP-04 saga: the order saga of WF-03/WF-04 (ADR-0004). Owns {@code saga.*}; depends on {@code platform},
 * {@code messaging}, {@code erp} and {@code sfwriter}. Implements {@code erp.port.CommandOutcomeListener} and
 * {@code sfwriter.port.SfWriteOutcomeListener} for its own commands and writes.
 */
@NullMarked
package dev.syncbridge.saga;

import org.jspecify.annotations.NullMarked;

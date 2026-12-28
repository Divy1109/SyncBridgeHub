/**
 * Platform (CMP-01): the shared kernel every module may use; it uses no module.
 *
 * <p>Owns schema {@code platform}: ENT-03 {@code leader_lease}, ENT-17 {@code flow_control}, ENT-18
 * {@code audit_event}, ENT-19 {@code ops_command}. Provides the clock port, ID generation, correlation context, the
 * error catalogue ({@link dev.syncbridge.platform.domain.ErrorCode}), RFC 9457 mapping, leases (WF-15), flow control
 * (WF-13), audit and the PII masking policy. See docs/07 CMP-01, ADR-0018, docs/13 §2–§3.
 */
@NullMarked
package dev.syncbridge.platform;

import org.jspecify.annotations.NullMarked;

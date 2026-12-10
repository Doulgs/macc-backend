/**
 * Validates the common record contract for Flyway-managed domain tables.
 * Writes stay in the scoped SQL services, where composite foreign keys,
 * explicit domain commands and transaction-local RLS are enforced.
 */
package com.andromeda.almach.persistence;

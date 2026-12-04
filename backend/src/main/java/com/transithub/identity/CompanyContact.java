package com.transithub.identity;

import java.util.UUID;

import org.jspecify.annotations.Nullable;

/** A member of a company's staff as crew screens show them: id, name and their own phone. */
public record CompanyContact(UUID id, String displayName, @Nullable String phone) {
}

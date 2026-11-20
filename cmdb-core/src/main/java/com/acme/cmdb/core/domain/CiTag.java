package com.acme.cmdb.core.domain;

import java.util.UUID;

/** One key/value label of a CI ({@code ci_tag}). */
public record CiTag(UUID ciId, String key, String value) {
}
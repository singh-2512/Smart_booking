package com.smartbooking.resources;

import java.util.List;

/** Descriptive fields of a resource, as supplied by an administrator. */
public record ResourceDetails(
        String name,
        String description,
        ResourceType type,
        String location,
        int capacity,
        List<String> amenities,
        String timezone) {
}

package com.smartbooking.resources;

import java.util.List;

/** Descriptive fields of a resource, as supplied by an administrator (RES-02..07). */
public record ResourceDetails(
        String name,
        String description,
        ResourceType type,
        String location,
        int capacity,
        List<String> amenities,
        String timezone) {
}

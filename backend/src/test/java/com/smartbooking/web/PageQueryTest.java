package com.smartbooking.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;

class PageQueryTest {

    private static final PageQuery.SortSpec SPEC = new PageQuery.SortSpec(
            Map.of("name", "name", "capacity", "capacity"), Sort.by("name"), "id");

    @Test
    void defaultsToFirstPageOfTwentySortedByDefaultThenId() {
        Pageable pageable = PageQuery.of(null, null, null, SPEC).toPageable();

        assertThat(pageable.getPageNumber()).isZero();
        assertThat(pageable.getPageSize()).isEqualTo(20);
        assertThat(pageable.getSort()).containsExactly(Sort.Order.asc("name"), Sort.Order.asc("id"));
    }

    @Test
    void mapsAllowedSortFieldAndDirection() {
        Pageable pageable = PageQuery.of(2, 50, "capacity,DESC", SPEC).toPageable();

        assertThat(pageable.getPageNumber()).isEqualTo(2);
        assertThat(pageable.getPageSize()).isEqualTo(50);
        assertThat(pageable.getSort()).containsExactly(Sort.Order.desc("capacity"), Sort.Order.asc("id"));
    }

    @Test
    void rejectsSortFieldOutsideAllowList() {
        assertThatThrownBy(() -> PageQuery.of(0, 20, "passwordHash,asc", SPEC))
                .isInstanceOfSatisfying(ApiException.class, ex -> {
                    assertThat(ex.problemType()).isEqualTo(ProblemType.VALIDATION_ERROR);
                    assertThat(fields(ex)).containsExactly("sort");
                });
    }

    @Test
    void rejectsBadDirection() {
        assertThatThrownBy(() -> PageQuery.of(0, 20, "name,sideways", SPEC))
                .isInstanceOfSatisfying(ApiException.class, ex -> assertThat(fields(ex)).containsExactly("sort"));
    }

    @Test
    void reportsEveryInvalidParameter() {
        assertThatThrownBy(() -> PageQuery.of(-1, 101, "nope", SPEC))
                .isInstanceOfSatisfying(ApiException.class,
                        ex -> assertThat(fields(ex)).containsExactlyInAnyOrder("page", "size", "sort"));
    }

    @Test
    void acceptsSizeBoundaries() {
        assertThat(PageQuery.of(0, 1, null, SPEC).size()).isEqualTo(1);
        assertThat(PageQuery.of(0, 100, null, SPEC).size()).isEqualTo(100);
    }

    @SuppressWarnings("unchecked")
    private static List<String> fields(ApiException ex) {
        return ((List<Map<String, String>>) ex.properties().get("errors")).stream().map(e -> e.get("field")).toList();
    }
}

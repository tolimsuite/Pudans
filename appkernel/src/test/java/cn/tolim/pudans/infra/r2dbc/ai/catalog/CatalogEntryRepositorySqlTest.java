package cn.tolim.pudans.infra.r2dbc.ai.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.r2dbc.spi.Row;
import io.r2dbc.spi.RowMetadata;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiFunction;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentMatchers;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.r2dbc.core.RowsFetchSpec;
import reactor.core.publisher.Mono;

@ExtendWith(MockitoExtension.class)
class CatalogEntryRepositorySqlTest {

    @Mock
    DatabaseClient databaseClient;

    @Mock
    DatabaseClient.GenericExecuteSpec executeSpec;

    @Mock
    RowsFetchSpec<Boolean> rows;

    private final List<String> queries = new ArrayList<>();

    private CatalogEntryRepository repository;

    @BeforeEach
    void setUp() {
        repository = new CatalogEntryRepository(databaseClient);
        lenient().when(databaseClient.sql(anyString())).thenAnswer(invocation -> {
            queries.add(invocation.getArgument(0));
            return executeSpec;
        });
        lenient().when(executeSpec.bind(anyString(), any())).thenReturn(executeSpec);
        lenient().when(executeSpec.map(ArgumentMatchers.<BiFunction<Row, RowMetadata, Boolean>>any()))
                .thenReturn(rows);
    }

    @Test
    void referenceQueryCoversTemplatesActivitiesAndWorks() {
        when(rows.one()).thenReturn(Mono.just(true));

        var result = repository.isReferenced("explore_category", "image-design").block();

        assertThat(result).isTrue();
        assertThat(queries).hasSize(1);
        assertThat(queries.getLast())
                .contains("FROM creation_templates")
                .contains("FROM activities")
                .contains("FROM works")
                .contains("category_key = :categoryKey");
        verify(executeSpec).bind("categoryKey", "image-design");
    }

    @Test
    void nonExploreKindsDoNotQueryCreationReferences() {
        assertThat(repository.isReferenced("asset_kind", "image").block()).isFalse();
        assertThat(queries).isEmpty();
    }
}

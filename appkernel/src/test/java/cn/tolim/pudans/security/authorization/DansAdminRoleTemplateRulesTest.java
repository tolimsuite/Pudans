package cn.tolim.pudans.security.authorization;

import static org.assertj.core.api.Assertions.assertThat;

import cn.tolim.pudans.contract.rbac.Role;
import java.io.InputStream;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpMethod;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.yaml.snakeyaml.Yaml;

class DansAdminRoleTemplateRulesTest {

    private static final String API_PREFIX = "/apis/api.pudans.tolim.cn/v1alpha1";

    private static final String TEMPLATE = "role-api-template-dans.yaml";

    private static final String AGENT_TEMPLATE = "role-api-template-agent.yaml";

    private static final String GENERATION_TEMPLATE = "role-api-template-generation.yaml";

    private static final String BUTTON_TEMPLATE = "role-button-template-dans.yaml";

    private static final String MENU_TEMPLATE =
            "extensions/workspace/console/workspace-console-menu-template-dans.yaml";

    private static final String TEMPLATE_REVIEW_MENU_TEMPLATE =
            "extensions/workspace/console/workspace-console-menu-template-template-review.yaml";

    private static final String BUILTIN_ROLE_TEMPLATE = "extensions/builtin/builtin-role-template-roles.yaml";

    @Test
    void aiRolesAllowPlatformChannelAndDefaultModelListing() throws Exception {
        assertAllowed("role-template-view-all-ai-channels", HttpMethod.GET, API_PREFIX + "/aichannels/-/all");
        assertAllowed(
                "role-template-view-all-ai-default-models",
                HttpMethod.GET,
                API_PREFIX + "/aidefaultmodels/-/all");
        assertAllowed(
                "role-template-view-all-ai-catalog",
                HttpMethod.GET,
                API_PREFIX + "/catalogentries");
        assertDenied(
                "role-template-view-all-ai-channels",
                HttpMethod.GET,
                API_PREFIX + "/aidefaultmodels/-/all");
    }

    @Test
    void contentRoleAllowsPlatformWorksTemplatesAndActivities() throws Exception {
        assertAllowed(
                "role-template-view-all-creation-content",
                HttpMethod.GET,
                API_PREFIX + "/works/-/all");
        assertAllowed(
                "role-template-view-all-creation-content",
                HttpMethod.GET,
                API_PREFIX + "/templates/-/all");
        assertAllowed(
                "role-template-view-all-creation-content",
                HttpMethod.GET,
                API_PREFIX + "/activities/-/all");
    }

    @Test
    void contentButtonRolesAllowReviewAndPublishingActions() throws Exception {
        assertAllowed(
                BUTTON_TEMPLATE,
                "role-template-approve-creation-content",
                HttpMethod.POST,
                API_PREFIX + "/templates/template-a/approve");
        assertAllowed(
                BUTTON_TEMPLATE,
                "role-template-approve-creation-content",
                HttpMethod.POST,
                API_PREFIX + "/works/work-a/approve");
        assertAllowed(
                BUTTON_TEMPLATE,
                "role-template-reject-creation-content",
                HttpMethod.POST,
                API_PREFIX + "/templates/template-a/reject");
        assertAllowed(
                BUTTON_TEMPLATE,
                "role-template-publish-creation-content",
                HttpMethod.POST,
                API_PREFIX + "/activities/activity-a/publish");
        assertAllowed(
                BUTTON_TEMPLATE,
                "role-template-publish-creation-content",
                HttpMethod.POST,
                API_PREFIX + "/templates/template-a/publish");
        assertAllowed(
                BUTTON_TEMPLATE,
                "role-template-approve-creation-content",
                HttpMethod.POST,
                API_PREFIX + "/templates/template-a/approve-publish");
        assertAllowed(
                BUTTON_TEMPLATE,
                "role-template-publish-creation-content",
                HttpMethod.POST,
                API_PREFIX + "/templates/template-a/approve-publish");
        assertAllowed(
                BUTTON_TEMPLATE,
                "role-template-unpublish-creation-content",
                HttpMethod.POST,
                API_PREFIX + "/works/work-a/unpublish");
        assertAllowed(
                BUTTON_TEMPLATE,
                "role-template-unpublish-creation-content",
                HttpMethod.POST,
                API_PREFIX + "/templates/template-a/unpublish");
        assertDenied(
                BUTTON_TEMPLATE,
                "role-template-approve-creation-content",
                HttpMethod.POST,
                API_PREFIX + "/works/work-a/reject");
    }

    @Test
    void contentButtonRolesCoverOperationsAndActivityManagement() throws Exception {
        assertAllowed(
                BUTTON_TEMPLATE,
                "role-template-edit-creation-content",
                HttpMethod.PUT,
                API_PREFIX + "/templates/template-a");
        assertAllowed(
                BUTTON_TEMPLATE,
                "role-template-edit-creation-content",
                HttpMethod.POST,
                API_PREFIX + "/templates");
        assertAllowed(
                BUTTON_TEMPLATE,
                "role-template-edit-creation-content",
                HttpMethod.GET,
                API_PREFIX + "/assets/-/items");
        assertDenied(
                BUTTON_TEMPLATE,
                "role-template-edit-creation-content",
                HttpMethod.GET,
                API_PREFIX + "/templates/-/all");
        assertAllowed(
                BUTTON_TEMPLATE,
                "role-template-archive-creation-content",
                HttpMethod.POST,
                API_PREFIX + "/activities/activity-a/archive");
        assertAllowed(
                BUTTON_TEMPLATE,
                "role-template-move-creation-content-category",
                HttpMethod.PUT,
                API_PREFIX + "/templates/template-a/category");
        assertAllowed(
                BUTTON_TEMPLATE,
                "role-template-manage-creation-activities",
                HttpMethod.POST,
                API_PREFIX + "/activities/-/create");
        assertAllowed(
                BUTTON_TEMPLATE,
                "role-template-manage-creation-activities",
                HttpMethod.GET,
                API_PREFIX + "/assets/-/all");
        assertAllowed(
                BUTTON_TEMPLATE,
                "role-template-manage-creation-activities",
                HttpMethod.PUT,
                API_PREFIX + "/activities/activity-a");
        assertAllowed(
                BUTTON_TEMPLATE,
                "role-template-review-activity-submissions",
                HttpMethod.GET,
                API_PREFIX + "/activities/activity-a/submission-queue");
        assertAllowed(
                BUTTON_TEMPLATE,
                "role-template-review-activity-submissions",
                HttpMethod.POST,
                API_PREFIX + "/activities/activity-a/submission-queue/submission-a/approve");
        assertAllowed(
                BUTTON_TEMPLATE,
                "role-template-delete-creation-work",
                HttpMethod.DELETE,
                API_PREFIX + "/works/work-a");
        assertDenied(
                BUTTON_TEMPLATE,
                "role-template-review-activity-submissions",
                HttpMethod.DELETE,
                API_PREFIX + "/works/work-a");
    }

    @Test
    void contentCategoryRolesManageExploreCategoriesOnly() throws Exception {
        assertAllowed(
                BUTTON_TEMPLATE,
                "role-template-manage-creation-content-categories",
                HttpMethod.GET,
                API_PREFIX + "/contentcategories");
        assertAllowed(
                BUTTON_TEMPLATE,
                "role-template-manage-creation-content-categories",
                HttpMethod.POST,
                API_PREFIX + "/contentcategories");
        assertAllowed(
                BUTTON_TEMPLATE,
                "role-template-manage-creation-content-categories",
                HttpMethod.PATCH,
                API_PREFIX + "/contentcategories/category-a");
        assertAllowed(
                BUTTON_TEMPLATE,
                "role-template-manage-creation-content-categories",
                HttpMethod.DELETE,
                API_PREFIX + "/contentcategories/category-a");
        assertAllowed(
                "role-template-view-all-creation-content",
                HttpMethod.GET,
                API_PREFIX + "/contentcategories");
        assertDenied(
                BUTTON_TEMPLATE,
                "role-template-approve-creation-content",
                HttpMethod.GET,
                API_PREFIX + "/contentcategories");
        assertDenied(
                BUTTON_TEMPLATE,
                "role-template-manage-creation-content-categories",
                HttpMethod.POST,
                API_PREFIX + "/catalogentries");
        assertDenied(
                "role-api-template-creation-content.yaml",
                "role-template-use-index-content",
                HttpMethod.GET,
                API_PREFIX + "/contentcategories");
    }

    @Test
    void sessionRoleAllowsPlatformWideListingAndSummary() throws Exception {
        assertAllowed("role-template-view-all-agent-sessions", HttpMethod.GET, API_PREFIX + "/agentsessions/-/all");
        assertAllowed(
                "role-template-view-all-agent-sessions",
                HttpMethod.GET,
                API_PREFIX + "/agentsessions/-/all-summary");
        assertDenied(
                "role-template-view-all-agent-sessions",
                HttpMethod.GET,
                API_PREFIX + "/generationtasks/-/all");
    }

    @Test
    void sandboxRoleAllowsPlatformWideListing() throws Exception {
        assertAllowed("role-template-view-all-agent-sandboxes", HttpMethod.GET, API_PREFIX + "/sandboxes/-/all");
        assertDenied(
                "role-template-view-all-agent-sandboxes",
                HttpMethod.GET,
                API_PREFIX + "/agentsessions/-/all");
    }

    @Test
    void memoryRoleAllowsPlatformWideJobListing() throws Exception {
        assertAllowed("role-template-view-all-memory-jobs", HttpMethod.GET, API_PREFIX + "/memoryjobs/-/all");
    }

    @Test
    void generationRolesAllowPlatformListingAndForceCancel() throws Exception {
        assertAllowed(
                "role-template-view-all-generation-tasks",
                HttpMethod.GET,
                API_PREFIX + "/generationtasks/-/all");
        assertAllowed(
                "role-template-view-all-generation-tasks",
                HttpMethod.GET,
                API_PREFIX + "/generationtasks/-/failed");
        assertAllowed(
                "role-api-template-generation.yaml",
                "role-template-view-generation-tasks",
                HttpMethod.GET,
                API_PREFIX + "/generationtasks/-/results");
        assertAllowed(
                "role-template-force-cancel-generation-tasks",
                HttpMethod.POST,
                API_PREFIX + "/generationtasks/task-a/force-cancel");
        assertDenied(
                "role-template-view-all-generation-tasks",
                HttpMethod.POST,
                API_PREFIX + "/generationtasks/task-a/force-cancel");
        assertAllowed(
                BUTTON_TEMPLATE,
                "role-template-edit-generation-task-notes",
                HttpMethod.PUT,
                API_PREFIX + "/generationtasks/task-a/note");
        assertDenied(
                "role-template-view-all-generation-tasks",
                HttpMethod.PUT,
                API_PREFIX + "/generationtasks/task-a/note");
    }

    @Test
    void creationAssetsRoleAllowsPlatformAssetsAndSubjects() throws Exception {
        assertAllowed("role-template-view-all-creation-assets", HttpMethod.GET, API_PREFIX + "/assets/-/all");
        assertAllowed(
                "role-template-view-all-creation-assets",
                HttpMethod.GET,
                API_PREFIX + "/assets/-/all-facets");
        assertAllowed("role-template-view-all-creation-assets", HttpMethod.GET, API_PREFIX + "/subjects/-/all");
    }

    @Test
    void regularUserRolesStillCannotUseAdministrativeRoutes() throws Exception {
        assertDenied(
                "role-api-template-ai.yaml",
                "role-template-view-ai-config",
                HttpMethod.GET,
                API_PREFIX + "/aichannels/-/all");
        assertDenied(
                "role-api-template-ai.yaml",
                "role-template-view-ai-config",
                HttpMethod.GET,
                API_PREFIX + "/aidefaultmodels/-/all");
        assertDenied(
                "role-api-template-creation-content.yaml",
                "role-template-use-index-content",
                HttpMethod.GET,
                API_PREFIX + "/works/-/all");
        assertDenied(
                "role-api-template-creation-content.yaml",
                "role-template-use-index-content",
                HttpMethod.GET,
                API_PREFIX + "/templates/-/all");
        assertDenied(
                "role-api-template-creation-content.yaml",
                "role-template-use-index-content",
                HttpMethod.GET,
                API_PREFIX + "/activities/-/all");
        assertDenied(
                "role-api-template-creation-content.yaml",
                "role-template-use-index-content",
                HttpMethod.POST,
                API_PREFIX + "/works/work-a/approve");
        assertDenied(
                "role-api-template-creation-content.yaml",
                "role-template-use-index-content",
                HttpMethod.POST,
                API_PREFIX + "/templates/template-a/publish");
        assertDenied(
                "role-api-template-creation-content.yaml",
                "role-template-use-index-content",
                HttpMethod.POST,
                API_PREFIX + "/activities/activity-a/unpublish");
        assertDenied(
                "role-api-template-creation-content.yaml",
                "role-template-use-index-content",
                HttpMethod.GET,
                API_PREFIX + "/activities/activity-a/submission-queue");
        assertDenied(
                "role-api-template-creation-content.yaml",
                "role-template-use-index-content",
                HttpMethod.POST,
                API_PREFIX + "/activities/-/create");
        assertDenied(
                "role-api-template-creation-content.yaml",
                "role-template-use-index-content",
                HttpMethod.PUT,
                API_PREFIX + "/activities/activity-a");
        assertDenied(
                "role-api-template-creation-content.yaml",
                "role-template-use-index-content",
                HttpMethod.DELETE,
                API_PREFIX + "/works/work-a");
        assertDenied(
                AGENT_TEMPLATE,
                "role-template-view-agent-sessions",
                HttpMethod.GET,
                API_PREFIX + "/agentsessions/-/all");
        assertDenied(
                AGENT_TEMPLATE,
                "role-template-view-agent-sandboxes",
                HttpMethod.GET,
                API_PREFIX + "/sandboxes/-/all");
        assertDenied(
                GENERATION_TEMPLATE,
                "role-template-view-generation-tasks",
                HttpMethod.GET,
                API_PREFIX + "/generationtasks/-/all");
        assertDenied(
                GENERATION_TEMPLATE,
                "role-template-manage-generation-tasks",
                HttpMethod.POST,
                API_PREFIX + "/generationtasks/task-a/force-cancel");
    }

    @Test
    void regularCreatorsCanDraftPublishAndSubmitTemplates() throws Exception {
        assertAllowed(
                "role-api-template-creation-content.yaml",
                "role-template-use-index-content",
                HttpMethod.POST,
                API_PREFIX + "/templates/-/draft");
        assertAllowed(
                "role-api-template-creation-content.yaml",
                "role-template-use-index-content",
                HttpMethod.POST,
                API_PREFIX + "/templates/-/publish");
        assertAllowed(
                "role-api-template-creation-content.yaml",
                "role-template-use-index-content",
                HttpMethod.POST,
                API_PREFIX + "/templates/template-a/submit");
    }

    @Test
    void templateReviewMenuIsGrantedOnlyToTheSystemAdminRole() throws Exception {
        assertThat(dependencies(TEMPLATE_REVIEW_MENU_TEMPLATE, "role-template-view-dans-template-review"))
                .containsExactly("role-template-view-all-creation-content");
        assertThat(dependencies(BUILTIN_ROLE_TEMPLATE, "system-admin-role"))
                .contains("role-template-view-dans-template-review");
        assertThat(dependencies(BUILTIN_ROLE_TEMPLATE, "normal-role"))
                .doesNotContain("role-template-view-dans-template-review");
    }

    @Test
    void voiceRolesSeparatePersonalUseFromPlatformAdministration() throws Exception {
        assertAllowed(
                "role-api-template-creation-content.yaml",
                "role-template-use-index-content",
                HttpMethod.GET,
                API_PREFIX + "/voices/-/mine");
        assertAllowed(
                "role-api-template-creation-content.yaml",
                "role-template-use-index-content",
                HttpMethod.GET,
                API_PREFIX + "/voices/-/public");
        assertAllowed(
                "role-api-template-creation-content.yaml",
                "role-template-use-index-content",
                HttpMethod.GET,
                API_PREFIX + "/voices/voice-a/view");
        assertAllowed(
                "role-api-template-creation-content.yaml",
                "role-template-use-index-content",
                HttpMethod.POST,
                API_PREFIX + "/voices/-/create");
        assertAllowed(
                "role-api-template-creation-content.yaml",
                "role-template-use-index-content",
                HttpMethod.PUT,
                API_PREFIX + "/voices/voice-a");
        assertAllowed(
                "role-api-template-creation-content.yaml",
                "role-template-use-index-content",
                HttpMethod.POST,
                API_PREFIX + "/voices/voice-a/archive");
        assertDenied(
                "role-api-template-creation-content.yaml",
                "role-template-use-index-content",
                HttpMethod.PUT,
                API_PREFIX + "/voices/voice-a/manage");
        assertDenied(
                "role-api-template-creation-content.yaml",
                "role-template-use-index-content",
                HttpMethod.POST,
                API_PREFIX + "/voices/voice-a/manage/archive");
        assertDenied(
                "role-api-template-creation-content.yaml",
                "role-template-use-index-content",
                HttpMethod.GET,
                API_PREFIX + "/voices/-/all");
        assertDenied(
                "role-api-template-creation-content.yaml",
                "role-template-use-index-content",
                HttpMethod.POST,
                API_PREFIX + "/voices/-/create-system");
        assertDenied(
                "role-api-template-creation-content.yaml",
                "role-template-use-index-content",
                HttpMethod.POST,
                API_PREFIX + "/voices/voice-a/publish");
        assertDenied(
                "role-api-template-creation-content.yaml",
                "role-template-use-index-content",
                HttpMethod.POST,
                API_PREFIX + "/voices/voice-a/disable");

        assertAllowed(
                "role-template-view-all-voices",
                HttpMethod.GET,
                API_PREFIX + "/voices/-/all");
        assertAllowed(
                "role-template-view-all-voices",
                HttpMethod.GET,
                API_PREFIX + "/voices/voice-a/view");
        assertDenied(
                "role-template-view-all-voices",
                HttpMethod.POST,
                API_PREFIX + "/voices/-/create-system");

        assertAllowed(
                BUTTON_TEMPLATE,
                "role-template-manage-voices",
                HttpMethod.POST,
                API_PREFIX + "/voices/-/create-system");
        assertAllowed(
                BUTTON_TEMPLATE,
                "role-template-manage-voices",
                HttpMethod.PUT,
                API_PREFIX + "/voices/voice-a");
        assertAllowed(
                BUTTON_TEMPLATE,
                "role-template-manage-voices",
                HttpMethod.POST,
                API_PREFIX + "/voices/voice-a/archive");
        assertAllowed(
                BUTTON_TEMPLATE,
                "role-template-manage-voices",
                HttpMethod.PUT,
                API_PREFIX + "/voices/voice-a/manage");
        assertAllowed(
                BUTTON_TEMPLATE,
                "role-template-manage-voices",
                HttpMethod.POST,
                API_PREFIX + "/voices/voice-a/manage/archive");
        assertAllowed(
                BUTTON_TEMPLATE,
                "role-template-manage-voices",
                HttpMethod.POST,
                API_PREFIX + "/voices/voice-a/publish");
        assertAllowed(
                BUTTON_TEMPLATE,
                "role-template-manage-voices",
                HttpMethod.POST,
                API_PREFIX + "/voices/voice-a/disable");
    }

    @Test
    void dansMenusSeparateReadAccessFromAdministrativeButtons() throws Exception {
        assertThat(dependencies(MENU_TEMPLATE, "role-template-view-dans-creation-tasks"))
                .containsExactly("role-template-view-all-generation-tasks");
        assertThat(uiPermissions(MENU_TEMPLATE, "role-template-view-dans-creation-tasks"))
                .containsExactly("creation-tasks:view", "creation-failed-tasks:view");
        assertThat(dependencies(MENU_TEMPLATE, "role-template-view-dans-creation-content"))
                .containsExactly("role-template-view-all-creation-content");
        assertThat(dependencies(MENU_TEMPLATE, "role-template-view-dans-voice-library"))
                .containsExactly("role-template-view-all-voices");
    }

    @Test
    void dansOverviewMenuAllowsOnlyTheOverviewReadEndpoint() throws Exception {
        assertThat(evaluateAt(
                        MENU_TEMPLATE,
                        "role-template-view-dans-overview",
                        HttpMethod.GET,
                        API_PREFIX + "/dans/-/overview"))
                .as("expected allow for the DANS overview read endpoint")
                .isTrue();
        assertThat(evaluateAt(
                        MENU_TEMPLATE,
                        "role-template-view-dans-overview",
                        HttpMethod.POST,
                        API_PREFIX + "/dans/-/overview"))
                .as("expected deny for creating the DANS overview")
                .isFalse();
        assertThat(evaluateAt(
                        MENU_TEMPLATE,
                        "role-template-view-dans-overview",
                        HttpMethod.GET,
                        API_PREFIX + "/assets/-/all"))
                .as("expected deny for unrelated administrative resources")
                .isFalse();
    }

    private static void assertAllowed(String roleName, HttpMethod method, String path)
            throws Exception {
        assertAllowed(TEMPLATE, roleName, method, path);
    }

    private static void assertAllowed(
            String template, String roleName, HttpMethod method, String path) throws Exception {
        assertThat(evaluate(template, roleName, method, path))
                .as("expected allow for %s %s in %s", method, path, roleName)
                .isTrue();
    }

    private static void assertDenied(String roleName, HttpMethod method, String path)
            throws Exception {
        assertDenied(TEMPLATE, roleName, method, path);
    }

    private static void assertDenied(
            String template, String roleName, HttpMethod method, String path) throws Exception {
        assertThat(evaluate(template, roleName, method, path))
                .as("expected deny for %s %s in %s", method, path, roleName)
                .isFalse();
    }

    private static boolean evaluate(
            String template, String roleName, HttpMethod method, String path) throws Exception {
        return evaluateAt(templateResource(template), roleName, method, path);
    }

    @SuppressWarnings("unchecked")
    private static boolean evaluateAt(
            String resource, String roleName, HttpMethod method, String path) throws Exception {
        var requestInfo =
                RequestInfoFactory.INSTANCE.newRequestInfo(
                        MockServerHttpRequest.method(method, path).build());
        var visitor = new AuthorizingVisitor(new AttributesRecord(requestInfo));
        var role = roleAt(resource, roleName);
        var rules = (List<Map<String, Object>>) role.get("rules");
        if (rules == null) {
            return false;
        }
        for (var rule : rules) {
            visitor.visit(resource, policyRule(rule), null);
        }
        return visitor.isAllowed();
    }

    private static String templateResource(String template) {
        var directory = template.startsWith("role-button-") ? "button" : "api";
        return "extensions/role/" + directory + "/" + template;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> roleAt(String resource, String roleName) throws Exception {
        try (InputStream input = new ClassPathResource(resource).getInputStream()) {
            for (var document : new Yaml().loadAll(input)) {
                if (document instanceof Map<?, ?> role) {
                    var metadata = (Map<String, Object>) role.get("metadata");
                    if (metadata != null && roleName.equals(metadata.get("name"))) {
                        return (Map<String, Object>) role;
                    }
                }
            }
        }
        throw new AssertionError("role template not found: " + roleName);
    }

    @SuppressWarnings("unchecked")
    private static List<String> dependencies(String resource, String roleName) throws Exception {
        var metadata = (Map<String, Object>) roleAt(resource, roleName).get("metadata");
        var annotations = (Map<String, Object>) metadata.get("annotations");
        return (List<String>) new Yaml().load((String) annotations.get(Role.ROLE_DEPENDENCIES_ANNO));
    }

    @SuppressWarnings("unchecked")
    private static List<String> uiPermissions(String resource, String roleName) throws Exception {
        var metadata = (Map<String, Object>) roleAt(resource, roleName).get("metadata");
        var annotations = (Map<String, Object>) metadata.get("annotations");
        return (List<String>) new Yaml().load((String) annotations.get(Role.UI_PERMISSIONS_ANNO));
    }

    private static Role.PolicyRule policyRule(Map<String, Object> rule) {
        return new Role.PolicyRule.Builder()
                .apiGroups(strings(rule.get("apiGroups")))
                .resources(strings(rule.get("resources")))
                .resourceNames(strings(rule.get("resourceNames")))
                .verbs(strings(rule.get("verbs")))
                .build();
    }

    @SuppressWarnings("unchecked")
    private static String[] strings(Object value) {
        return value == null ? new String[] {} : ((List<String>) value).toArray(String[]::new);
    }
}

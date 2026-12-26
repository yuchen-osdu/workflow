/*
 *  Copyright 2020-2025 Google LLC
 *  Copyright 2020-2025 EPAM Systems, Inc
 *
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *
 *    http://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

package org.opengroup.osdu.workflow.services;

import static java.lang.String.format;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.opengroup.osdu.workflow.service.AirflowV2WorkflowEngineExtension.GET_RUN_TASKS_ERROR_MESSAGE;
import static org.opengroup.osdu.workflow.service.AirflowV2WorkflowEngineExtension.GET_TASKS_XCOM_ERROR_MESSAGE;
import static org.opengroup.osdu.workflow.service.AirflowV2WorkflowEngineExtension.GET_XCOM_VALUES_ERROR_MESSAGE;
import static org.opengroup.osdu.workflow.service.AirflowV2WorkflowEngineExtension.TASK_INSTANCES;
import static org.opengroup.osdu.workflow.service.AirflowV2WorkflowEngineExtension.XCOM_ENTRIES;
import static org.opengroup.osdu.workflow.service.AirflowV2WorkflowEngineExtension.XCOM_VALUES;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;
import com.sun.jersey.api.client.Client;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import javax.ws.rs.HttpMethod;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.opengroup.osdu.core.common.model.http.DpsHeaders;
import org.opengroup.osdu.workflow.config.AirflowConfig;
import org.opengroup.osdu.workflow.model.ClientResponse;
import org.opengroup.osdu.workflow.provider.interfaces.IAirflowApiClient;
import org.opengroup.osdu.workflow.service.AirflowV2WorkflowEngineExtension;
import org.opengroup.osdu.workflow.service.AirflowV3WorkflowEngineExtension;

@ExtendWith(MockitoExtension.class)
public class IWorkflowEngineExtensionTest {

  public static final String WORKFLOW_NAME = "test_workflow";
  public static final String DAG_RUN_ID = "test_id";
  public static final String LAST_TASK_ID = "update_status_finished";
  public static final String SAVED_RECORDS_XCOM_KEY = "saved_record_ids";
  public static final String SKIPPED_RECORDS_XCOM_KEY = "skipped_ids";
  /**
   * Real-world XCom key from EDS Naturalization DAGs. Spaces / leading ':' break Jersey
   * {@code Client.resource} / {@code URI.create} when left unencoded in the path (#475).
   *
   *   Not asserted (buggy — fails URI.create):
   *
   *   https://airflow.example/api/v1/dags/test_workflow/dagRuns/test_id/taskInstances/update_status_finished/xcomEntries/:10. EDS Naturalization DAG Run ID
   *
   *   Asserted (fixed — valid URI):
   *
   *   https://airflow.example/api/v1/dags/test_workflow/dagRuns/test_id/taskInstances/update_status_finished/xcomEntries/%3A10.%20EDS%20Naturalization%20DAG%20Run
   *   %20ID
   */
  public static final String XCOM_KEY_WITH_RESERVED_CHARS = ":10. EDS Naturalization DAG Run ID";
  public static final String AIRFLOW_RESP_DIR = "airflow_responses/";
  public static final String AIRFLOW_RESPONSES_TASK_INSTANCES_JSON =
      AIRFLOW_RESP_DIR + "task-instances.json";
  public static final String AIRFLOW_RESPONSES_XCOM_KEYS_JSON = AIRFLOW_RESP_DIR + "xcom_keys.json";
  public static final String AIRFLOW_RESPONSES_XCOM_SAVED_RECORD_IDS_JSON =
      AIRFLOW_RESP_DIR + "xcom_saved_record_ids.json";
  public static final String AIRFLOW_RESPONSES_XCOM_SKIPPED_IDS_JSON =
      AIRFLOW_RESP_DIR + "xcom_skipped_ids.json";
  public static final String AIRFLOW_RESPONSES_EXPECTED_RESP_JSON =
      AIRFLOW_RESP_DIR + "expected_resp.json";

  @Mock private Client client;

  @Mock private AirflowConfig airflowConfig;

  @Mock private DpsHeaders dpsHeaders;

  @Mock IAirflowApiClient airflowApiClient;

  @InjectMocks AirflowV2WorkflowEngineExtension engineExtension;

  @Test
  void getLatestTaskDetails_airflow3KeepsNativeXcomValues() throws JacksonException {
    String tasksEndpoint =
        format("api/v2/dags/%s/dagRuns/%s/taskInstances", WORKFLOW_NAME, DAG_RUN_ID);
    String xcomEntriesEndpoint = tasksEndpoint + "/" + LAST_TASK_ID + "/xcomEntries";
    String skippedIds = """
        {"provide_manifest_integrity_task":[{"id":"osdu:master-data--Well:missing-parent"}]}
        """.strip();
    String xcomKeys = """
        {"xcom_entries":[{"key":"skipped_ids"},{"key":"skipped_ids_truncated"},
                         {"key":"record_ids"},{"key":"saved_record_ids"},{"key":"errors"},
                         {"key":"errors_truncated"},{"key":"return_value"},
                         {"key":"boolean_value"},{"key":"decimal_value"},{"key":"text_value"},
                         {"key":"null_value"},{"key":"missing_value"}]}
        """;
    stubAirflowResponses(Map.ofEntries(
        Map.entry(tasksEndpoint, readRespBodyFromFile(AIRFLOW_RESPONSES_TASK_INSTANCES_JSON).toString()),
        Map.entry(xcomEntriesEndpoint, xcomKeys),
        Map.entry(xcomEntriesEndpoint + "/skipped_ids", "{\"value\":" + skippedIds + "}"),
        Map.entry(xcomEntriesEndpoint + "/skipped_ids_truncated", "{\"value\":2}"),
        Map.entry(xcomEntriesEndpoint + "/record_ids", "{\"value\":[\"well-1\"]}"),
        Map.entry(xcomEntriesEndpoint + "/saved_record_ids", "{\"value\":{\"storage\":[\"well-1\"]}}"),
        Map.entry(xcomEntriesEndpoint + "/errors", "{\"value\":[{\"message\":\"test error\"}]}"),
        Map.entry(xcomEntriesEndpoint + "/errors_truncated", "{\"value\":3}"),
        Map.entry(xcomEntriesEndpoint + "/return_value", "{\"value\":{\"other\":\"data\"}}"),
        Map.entry(xcomEntriesEndpoint + "/boolean_value", "{\"value\":false}"),
        Map.entry(xcomEntriesEndpoint + "/decimal_value", "{\"value\":1.25}"),
        Map.entry(xcomEntriesEndpoint + "/text_value", "{\"value\":\"  already text  \"}"),
        Map.entry(xcomEntriesEndpoint + "/null_value", "{\"value\":null}"),
        Map.entry(xcomEntriesEndpoint + "/missing_value", "{}")));

    ObjectNode details = (ObjectNode) new AirflowV3WorkflowEngineExtension(airflowApiClient)
        .getLatestTaskDetails(WORKFLOW_NAME, DAG_RUN_ID);
    JsonNode xcom = details.get("xcom");
    assertXcomString(xcom, SKIPPED_RECORDS_XCOM_KEY, skippedIds);
    assertXcomString(xcom, "skipped_ids_truncated", "2");
    assertXcomString(xcom, "record_ids", "[\"well-1\"]");
    assertXcomString(xcom, SAVED_RECORDS_XCOM_KEY, "{\"storage\":[\"well-1\"]}");
    assertXcomString(xcom, "errors", "[{\"message\":\"test error\"}]");
    assertXcomString(xcom, "errors_truncated", "3");
    assertXcomString(xcom, "return_value", "{\"other\":\"data\"}");
    assertXcomString(xcom, "boolean_value", "false");
    assertXcomString(xcom, "decimal_value", "1.25");
    assertXcomString(xcom, "text_value", "  already text  ");
    assertTrue(xcom.path("null_value").isNull());
    assertTrue(xcom.path("missing_value").isNull());
  }

  @Test
  void getLatestTaskDetails_preservesExistingAirflow2TextAndSerializesAirflow3Json()
      throws JacksonException {
    String airflow2Tasks = format(TASK_INSTANCES, WORKFLOW_NAME, DAG_RUN_ID);
    String airflow2Entries = format(XCOM_ENTRIES, WORKFLOW_NAME, DAG_RUN_ID, LAST_TASK_ID);
    String airflow3Tasks = format("api/v2/dags/%s/dagRuns/%s/taskInstances", WORKFLOW_NAME, DAG_RUN_ID);
    String airflow3Entries = airflow3Tasks + "/" + LAST_TASK_ID + "/xcomEntries";
    String tasks = readRespBodyFromFile(AIRFLOW_RESPONSES_TASK_INSTANCES_JSON).toString();
    String keys = "{\"xcom_entries\":[{\"key\":\"saved_record_ids\"}]}";
    String recordId = "osdu:master-data--ActivityTemplate:CSDJ-ActivityTemplate-GC";
    String savedIdsJson = "{\"process_single_manifest_file_task\":[\"" + recordId + "\"]}";
    stubAirflowResponses(Map.of(
        airflow2Tasks, tasks,
        airflow2Entries, keys,
        airflow2Entries + "/" + SAVED_RECORDS_XCOM_KEY,
        readRespBodyFromFile(AIRFLOW_RESPONSES_XCOM_SAVED_RECORD_IDS_JSON).toString(),
        airflow3Tasks, tasks,
        airflow3Entries, keys,
        airflow3Entries + "/" + SAVED_RECORDS_XCOM_KEY, "{\"value\":" + savedIdsJson + "}"));

    ObjectNode airflow2 = (ObjectNode) engineExtension.getLatestTaskDetails(WORKFLOW_NAME, DAG_RUN_ID);
    ObjectNode airflow3 = (ObjectNode) new AirflowV3WorkflowEngineExtension(airflowApiClient)
        .getLatestTaskDetails(WORKFLOW_NAME, DAG_RUN_ID);
    assertXcomString(airflow2.path("xcom"), SAVED_RECORDS_XCOM_KEY,
        "{'process_single_manifest_file_task': ['" + recordId + "']}");
    assertXcomString(airflow3.path("xcom"), SAVED_RECORDS_XCOM_KEY, savedIdsJson);
  }

  private void stubAirflowResponses(Map<String, String> bodies) {
    doAnswer(
            invocation -> {
              String endpoint = invocation.getArgument(1);
              assertTrue(bodies.containsKey(endpoint), () -> "Unexpected endpoint " + endpoint);
              return ClientResponse.builder().responseBody(bodies.get(endpoint)).build();
            })
        .when(airflowApiClient)
        .callAirflow(eq(HttpMethod.GET), anyString(), isNull(), isNull(), anyString());
  }

  private static void assertXcomString(JsonNode xcom, String key, String expected) {
    JsonNode value = xcom.path(key);
    assertTrue(value.isString(), () -> key + " should be a string, got " + value);
    assertEquals(expected, value.stringValue(), key);
  }

  @Test
  void testGetLastDetails() throws JacksonException {
    ClientResponse tasksResponse =
        ClientResponse.builder()
            .responseBody(readRespBodyFromFile(AIRFLOW_RESPONSES_TASK_INSTANCES_JSON))
            .build();

    String endpoint = format(TASK_INSTANCES, WORKFLOW_NAME, DAG_RUN_ID);
    String tasksErrMsg = format(GET_RUN_TASKS_ERROR_MESSAGE, DAG_RUN_ID, WORKFLOW_NAME);

    doReturn(tasksResponse)
        .when(airflowApiClient)
        .callAirflow(HttpMethod.GET, endpoint, null, null, tasksErrMsg);

    String taskXcomEntriesEndpoint = format(XCOM_ENTRIES, WORKFLOW_NAME, DAG_RUN_ID, LAST_TASK_ID);
    String xcomEntriesErrMsg = format(GET_TASKS_XCOM_ERROR_MESSAGE, LAST_TASK_ID);

    ClientResponse xcomKeysResponse =
        ClientResponse.builder()
            .responseBody(readRespBodyFromFile(AIRFLOW_RESPONSES_XCOM_KEYS_JSON))
            .build();

    doReturn(xcomKeysResponse)
        .when(airflowApiClient)
        .callAirflow(HttpMethod.GET, taskXcomEntriesEndpoint, null, null, xcomEntriesErrMsg);

    String savedRecordIds =
        format(XCOM_VALUES, WORKFLOW_NAME, DAG_RUN_ID, LAST_TASK_ID, SAVED_RECORDS_XCOM_KEY);
    String xcomValErrMsg = format(GET_XCOM_VALUES_ERROR_MESSAGE, LAST_TASK_ID);

    ClientResponse xcomValSavedRecordEndpoint =
        ClientResponse.builder()
            .responseBody(readRespBodyFromFile(AIRFLOW_RESPONSES_XCOM_SAVED_RECORD_IDS_JSON))
            .build();

    doReturn(xcomValSavedRecordEndpoint)
        .when(airflowApiClient)
        .callAirflow(HttpMethod.GET, savedRecordIds, null, null, xcomValErrMsg);

    String skippedRecordIds =
        format(XCOM_VALUES, WORKFLOW_NAME, DAG_RUN_ID, LAST_TASK_ID, SKIPPED_RECORDS_XCOM_KEY);

    ClientResponse xcomValSkippedRecordEndpoint =
        ClientResponse.builder()
            .responseBody(readRespBodyFromFile(AIRFLOW_RESPONSES_XCOM_SKIPPED_IDS_JSON))
            .build();

    doReturn(xcomValSkippedRecordEndpoint)
        .when(airflowApiClient)
        .callAirflow(HttpMethod.GET, skippedRecordIds, null, null, xcomValErrMsg);

    Object lastDetails = engineExtension.getLatestTaskDetails(WORKFLOW_NAME, DAG_RUN_ID);

    ObjectMapper objectMapper = new ObjectMapper();
    Object expectedResponse = readRespBodyFromFile(AIRFLOW_RESPONSES_EXPECTED_RESP_JSON);
    JsonNode expectedValue = objectMapper.readValue(expectedResponse.toString(), ObjectNode.class);

    assertEquals(expectedValue, lastDetails);
  }

  /**
   * Reproduces #475: XCom value URLs must be legal for strict URI clients ({@code
   * BasicAuthAirflowApiClient} → Jersey {@code Client.resource} → {@code URI.create}). Unencoded
   * keys with spaces fail before the HTTP request is sent.
   */
  @Test
  void getLatestTaskDetails_xcomKeyWithReservedChars_buildsUriSafeEndpoint()
      throws JacksonException {
    String tasksEndpoint = format(TASK_INSTANCES, WORKFLOW_NAME, DAG_RUN_ID);
    String xcomEntriesEndpoint = format(XCOM_ENTRIES, WORKFLOW_NAME, DAG_RUN_ID, LAST_TASK_ID);
    String xcomKeysBody =
        """
        {
          "total_entries": 1,
          "xcom_entries": [
            { "key": "%s", "task_id": "%s" }
          ]
        }
        """
            .formatted(XCOM_KEY_WITH_RESERVED_CHARS, LAST_TASK_ID);
    String xcomValueBody =
        """
        {"key":"%s","value":"run-123"}
        """
            .formatted(XCOM_KEY_WITH_RESERVED_CHARS);

    List<String> capturedEndpoints = new ArrayList<>();
    doAnswer(
            invocation -> {
              String endpoint = invocation.getArgument(1);
              capturedEndpoints.add(endpoint);
              // Same constraint as BasicAuthAirflowApiClient / Jersey Client.resource(url).
              URI.create("https://airflow.example/" + endpoint);

              if (tasksEndpoint.equals(endpoint)) {
                return ClientResponse.builder()
                    .responseBody(readRespBodyFromFile(AIRFLOW_RESPONSES_TASK_INSTANCES_JSON))
                    .build();
              }
              if (xcomEntriesEndpoint.equals(endpoint)) {
                return ClientResponse.builder().responseBody(xcomKeysBody).build();
              }
              return ClientResponse.builder().responseBody(xcomValueBody).build();
            })
        .when(airflowApiClient)
        .callAirflow(eq(HttpMethod.GET), anyString(), isNull(), isNull(), anyString());

    assertDoesNotThrow(
        () -> engineExtension.getLatestTaskDetails(WORKFLOW_NAME, DAG_RUN_ID),
        "Airflow API path must be URI-safe when XCom keys contain spaces/reserved characters");

    String xcomValueEndpoint =
        capturedEndpoints.stream()
            .filter(endpoint -> endpoint.contains("/xcomEntries/"))
            .findFirst()
            .orElseThrow(() -> new AssertionError("Expected an XCom value endpoint to be called"));
    assertDoesNotThrow(() -> URI.create("https://airflow.example/" + xcomValueEndpoint));
  }

  private Object readRespBodyFromFile(String fileName) {
    InputStream resourceAsStream = this.getClass().getClassLoader().getResourceAsStream(fileName);
    StringBuilder stringBuilder = new StringBuilder();
    try {
      assert resourceAsStream != null;
      try (BufferedReader bufferedReader =
          new BufferedReader(new InputStreamReader(resourceAsStream))) {
        String line;
        while ((line = bufferedReader.readLine()) != null) {
          stringBuilder.append(line);
        }
      }
    } catch (IOException e) {
      throw new RuntimeException(e);
    }
    return stringBuilder.toString();
  }
}

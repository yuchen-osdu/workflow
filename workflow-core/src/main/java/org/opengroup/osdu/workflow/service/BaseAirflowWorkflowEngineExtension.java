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

package org.opengroup.osdu.workflow.service;

import static java.lang.String.format;
import static java.nio.charset.StandardCharsets.UTF_8;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import javax.ws.rs.HttpMethod;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.opengroup.osdu.core.common.model.http.AppException;
import org.opengroup.osdu.workflow.model.ClientResponse;
import org.opengroup.osdu.workflow.provider.interfaces.IAirflowApiClient;
import org.opengroup.osdu.workflow.provider.interfaces.IWorkflowEngineExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.util.UriUtils;

/**
 * Shared base for the Airflow 2 ({@code api/v1}) and Airflow 3 ({@code api/v2}) run-details
 * extensions (the {@code /latestInfo} endpoint). Holds the task-instance / XCom traversal logic and
 * response shapes, which are identical across the two Airflow versions; only the endpoint templates
 * differ and are provided by the subclasses.
 *
 * <p>The two concrete extensions are independent siblings, so neither depends on the other (e.g. an
 * Airflow 2 decommission does not impact Airflow 3).
 */
@Slf4j
@RequiredArgsConstructor
public abstract class BaseAirflowWorkflowEngineExtension implements IWorkflowEngineExtension {
  public static final String GET_RUN_TASKS_ERROR_MESSAGE =
      "Failed to fetch run tasks with id %s and name %s";
  public static final String GET_TASKS_XCOM_ERROR_MESSAGE =
      "Failed to fetch task xcom entries, task id %s";
  public static final String GET_XCOM_VALUES_ERROR_MESSAGE =
      "Failed to fetch xcom values for task id %s";
  public static final String TASK_INSTANCES_ELEMENT = "task_instances";
  public static final String END_DATE_ELEMENT = "end_date";
  public static final String TASK_ID_ELEMENT = "task_id";
  public static final String XCOM_ENTRIES_ELEMENT = "xcom_entries";
  public static final String KEY_ELEMENT = "key";
  public static final String XCOM_VALUE = "value";
  public static final String XCOM_RESP = "xcom";

  private final ObjectMapper om = new ObjectMapper();
  private final IAirflowApiClient airflowApiClient;

  /** Endpoint template for listing task instances of a DAG run (version-specific). */
  protected abstract String taskInstancesEndpointTemplate();

  /** Endpoint template for listing a task's XCom entries (version-specific). */
  protected abstract String xcomEntriesEndpointTemplate();

  /** Endpoint template for reading a single XCom value (version-specific). */
  protected abstract String xcomValuesEndpointTemplate();

  @Override
  public Object getLatestTaskDetails(String dagName, String runId) {
    try {
      List<Map<String, String>> tasksMap = getDagRunTasks(dagName, runId);

      Map<String, String> latestTask = findLatestTask(tasksMap);

      if (Objects.isNull(latestTask) || latestTask.isEmpty()) {
        log.info("Task instances not found for DAG: {} with runId: {}", dagName, runId);
        throw new AppException(HttpStatus.NOT_FOUND.value(), "Tasks not found", "Empty response.");
      }
      String latestTaskId = latestTask.get(TASK_ID_ELEMENT);

      List<String> xcomKeys = getTaskXcomKeys(dagName, runId, latestTaskId);

      Map<String, String> xcomKeyVal = getXcomKeyValues(dagName, runId, latestTaskId, xcomKeys);
      ObjectNode xcomKeyValJson = om.convertValue(xcomKeyVal, ObjectNode.class);
      ObjectNode taskJson = om.convertValue(latestTask, ObjectNode.class);
      taskJson.set(XCOM_RESP, xcomKeyValJson);
      return taskJson;
    } catch (JacksonException e) {
      log.error("Unable to process Airflow response.", e);
      final String error = "Unable to Process(Parse, Generate) JSON value";
      throw new AppException(HttpStatus.INTERNAL_SERVER_ERROR.value(), error, e.getMessage());
    }
  }

  private List<Map<String, String>> getDagRunTasks(String dagName, String runId)
      throws JacksonException {
    String taskInstancesEndpoint =
        format(
            taskInstancesEndpointTemplate(), encodePathSegment(dagName), encodePathSegment(runId));
    String tasksErrMsg = format(GET_RUN_TASKS_ERROR_MESSAGE, runId, dagName);

    ClientResponse taskListResponse =
        airflowApiClient.callAirflow(
            HttpMethod.GET, taskInstancesEndpoint, null, null, tasksErrMsg);

    JsonNode taskInstancesJson =
        om.readValue(taskListResponse.getResponseBody().toString(), JsonNode.class)
            .get(TASK_INSTANCES_ELEMENT);

    if (!taskInstancesJson.isArray()) {
      throw new AppException(
          HttpStatus.INTERNAL_SERVER_ERROR.value(),
          "Unexpected response format for Task list request.",
          "Airflow response:" + taskListResponse);
    }
    List<Map<String, String>> tasksMap = new ArrayList<>();
    for (JsonNode jsonNode : taskInstancesJson) {
      tasksMap.add(om.convertValue(jsonNode, Map.class));
    }
    return tasksMap;
  }

  private List<String> getTaskXcomKeys(String dagName, String runId, String latestTaskId)
      throws JacksonException {
    String taskXcomEntriesEndpoint =
        format(
            xcomEntriesEndpointTemplate(),
            encodePathSegment(dagName),
            encodePathSegment(runId),
            encodePathSegment(latestTaskId));
    String xcomEntriesErrMsg = format(GET_TASKS_XCOM_ERROR_MESSAGE, latestTaskId);

    ClientResponse entriesResponse =
        airflowApiClient.callAirflow(
            HttpMethod.GET, taskXcomEntriesEndpoint, null, null, xcomEntriesErrMsg);

    JsonNode entriesNode =
        om.readValue(entriesResponse.getResponseBody().toString(), JsonNode.class);

    JsonNode xcomEntries = entriesNode.get(XCOM_ENTRIES_ELEMENT);
    ArrayList<String> xcomKeys = new ArrayList<>();
    if (!xcomEntries.isArray()) {
      throw new AppException(
          HttpStatus.INTERNAL_SERVER_ERROR.value(),
          "Unexpected response format for Xcom keys request.",
          "Airflow response:" + entriesResponse);
    }
    for (JsonNode xcomEntry : xcomEntries) {
      xcomKeys.add(xcomEntry.get(KEY_ELEMENT).textValue());
    }
    return xcomKeys;
  }

  private Map<String, String> getXcomKeyValues(
      String dagName, String runId, String latestTaskId, List<String> xcomKeys)
      throws JacksonException {
    String xcomValErrMsg = format(GET_XCOM_VALUES_ERROR_MESSAGE, latestTaskId);
    Map<String, String> xcomKeyVal = new HashMap<>();
    for (String xcomKey : xcomKeys) {
      String xcomValueEndpoint =
          format(
              xcomValuesEndpointTemplate(),
              encodePathSegment(dagName),
              encodePathSegment(runId),
              encodePathSegment(latestTaskId),
              encodePathSegment(xcomKey));
      ClientResponse xcomValueResponse =
          airflowApiClient.callAirflow(HttpMethod.GET, xcomValueEndpoint, null, null, xcomValErrMsg);
      JsonNode xcomValue =
          om.readValue(xcomValueResponse.getResponseBody().toString(), JsonNode.class)
              .path(XCOM_VALUE);

      // Airflow 3 returns native JSON where Airflow 2 returned text.
      if (xcomValue.isString()) {
        xcomKeyVal.put(xcomKey, xcomValue.stringValue());
      } else if (xcomValue.isNull() || xcomValue.isMissingNode()) {
        xcomKeyVal.put(xcomKey, null);
      } else {
        xcomKeyVal.put(xcomKey, xcomValue.toString());
      }
    }
    return xcomKeyVal;
  }

  private static Map<String, String> findLatestTask(List<Map<String, String>> tasksMap) {
    return tasksMap.stream()
        .max(
            Comparator.comparing(
                map ->
                    LocalDateTime.parse(
                        map.get(END_DATE_ELEMENT), DateTimeFormatter.ISO_OFFSET_DATE_TIME)))
        .orElseThrow(
            () ->
                new AppException(
                    HttpStatus.INTERNAL_SERVER_ERROR.value(),
                    "Unable to locate latest task.",
                    String.format("Provided tasks: %s", StringUtils.join(tasksMap))));
  }

  private static String encodePathSegment(String pathSegment) {
    return UriUtils.encodePathSegment(pathSegment, UTF_8);
  }
}

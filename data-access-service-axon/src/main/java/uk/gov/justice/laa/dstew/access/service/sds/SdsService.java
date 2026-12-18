package uk.gov.justice.laa.dstew.access.service.sds;

import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.http.MediaType.APPLICATION_OCTET_STREAM;
import static org.springframework.http.MediaType.MULTIPART_FORM_DATA;

import java.net.MalformedURLException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.core.io.Resource;
import org.springframework.core.io.UrlResource;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.MultipartBodyBuilder;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.util.UriBuilder;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import uk.gov.justice.laa.dstew.access.document.DocumentFileSuffix;
import uk.gov.justice.laa.dstew.access.exception.FileConflictException;
import uk.gov.justice.laa.dstew.access.exception.ResourceNotFoundException;
import uk.gov.justice.laa.dstew.access.model.SdsHealthResponse;

/** Service class for interacting with the Secure Document Storage (SDS) API. */
@Service
@Slf4j
public class SdsService {

  private static final String SAVE_FILE_ENDPOINT = "/save_file";
  private static final String SAVE_OR_UPDATE_FILE_ENDPOINT = "/save_or_update_file";
  private static final String GET_FILE_ENDPOINT = "/get_file";
  private static final String DELETE_FILES_ENDPOINT = "/delete_files";
  private static final String HEALTH_ENDPOINT = "/health";

  private static final String FILE_KEY_PARAM = "file_key";
  private static final String FILE_KEYS_PARAM = "file_keys";
  private static final String BUCKET_NAME_FIELD = "bucketName";
  private static final String FOLDER_FIELD = "folder";
  private static final String PATH_SEPARATOR = "/";

  private final RestClient sdsRestClient;
  private final RestClient sdsDraftCleanupRestClient;

  private final SdsUploadResponseHandler sdsUploadResponseHandler;

  private final ObjectMapper objectMapper;

  @Value("${app.sds-api.bucket-name}")
  private String bucketName;

  /** Uses a separate no-retry client for draft cleanup while preserving legacy SDS calls. */
  public SdsService(
      @Qualifier("sdsRestClient") RestClient sdsRestClient,
      @Qualifier("sdsDraftCleanupRestClient") RestClient sdsDraftCleanupRestClient,
      SdsUploadResponseHandler sdsUploadResponseHandler,
      ObjectMapper objectMapper) {
    this.sdsRestClient = sdsRestClient;
    this.sdsDraftCleanupRestClient = sdsDraftCleanupRestClient;
    this.sdsUploadResponseHandler = sdsUploadResponseHandler;
    this.objectMapper = objectMapper;
  }

  /**
   * Save a file in the SDS service.
   *
   * @param applicationId the application ID used as folder name
   * @param file the file to be saved
   * @return the file URL response from SDS
   */
  public SdsUploadResult saveFile(UUID applicationId, MultipartFile file) {
    String folderName = applicationId.toString();
    Map<String, String> bodyMap = new HashMap<>();
    bodyMap.put(BUCKET_NAME_FIELD, bucketName);
    bodyMap.put(FOLDER_FIELD, folderName);

    MultipartBodyBuilder builder = buildMultipartBody(file, bodyMap);

    return sdsUploadResponseHandler
        .handle(
            sdsRestClient
                .post()
                .uri(SAVE_FILE_ENDPOINT)
                .contentType(MULTIPART_FORM_DATA)
                .body(builder.build())
                .retrieve()
                .onStatus(
                    status -> status.isSameCodeAs(HttpStatus.CONFLICT),
                    (request, response) -> {
                      throw new FileConflictException("File already exists in SDS");
                    }))
        .body(SdsUploadResult.class);
  }

  /**
   * Save a evidence document in SDS using a UUID document key.
   *
   * @param folderId the unique ID used as folder name
   * @param documentId the generated document ID used as file key
   * @param file the file to upload
   * @return the file URL response from SDS
   */
  public SdsUploadResult saveEvidenceFile(UUID folderId, UUID documentId, MultipartFile file) {
    Map<String, String> bodyMap =
        Map.of(
            BUCKET_NAME_FIELD,
            bucketName,
            FOLDER_FIELD,
            folderId.toString(),
            "key",
            documentId.toString());
    MultipartBodyBuilder builder =
        buildMultipartBody(
            file,
            bodyMap,
            evidenceFileName(documentId, Objects.requireNonNull(file.getOriginalFilename())));

    return sdsUploadResponseHandler
        .handle(
            sdsRestClient
                .post()
                .uri(SAVE_FILE_ENDPOINT)
                .contentType(MULTIPART_FORM_DATA)
                .body(builder.build())
                .retrieve()
                .onStatus(
                    status -> status.isSameCodeAs(HttpStatus.CONFLICT),
                    (request, response) -> {
                      throw new FileConflictException("File already exists in SDS");
                    }))
        .body(SdsUploadResult.class);
  }

  /**
   * Save or update a file in the SDS service.
   *
   * @param applicationId the application ID used as folder name
   * @param file the file to be saved or updated
   * @return the file URL response from SDS
   */
  public SdsUpdateResult saveOrUpdateFile(UUID applicationId, MultipartFile file) {
    Map<String, String> bodyMap =
        Map.of(BUCKET_NAME_FIELD, bucketName, FOLDER_FIELD, applicationId.toString());
    MultipartBodyBuilder builder = buildMultipartBody(file, bodyMap);

    return sdsUploadResponseHandler
        .handle(
            sdsRestClient
                .put()
                .uri(SAVE_OR_UPDATE_FILE_ENDPOINT)
                .contentType(MULTIPART_FORM_DATA)
                .body(builder.build())
                .retrieve())
        .body(SdsUpdateResult.class);
  }

  /**
   * Get the pre-signed download URL for a file from the SDS service.
   *
   * @param applicationId the application ID
   * @param documentId the document ID
   * @return the download URL response from SDS
   */
  public SdsDownloadResult getFile(UUID applicationId, String documentId) {
    String fileKey = buildFileKey(applicationId, documentId);

    return sdsRestClient
        .get()
        .uri(
            uriBuilder ->
                uriBuilder.path(GET_FILE_ENDPOINT).queryParam(FILE_KEY_PARAM, fileKey).build())
        .accept(APPLICATION_JSON)
        .retrieve()
        .onStatus(
            status -> status.value() == HttpStatus.NOT_FOUND.value(),
            (request, _) -> {
              throw new ResourceNotFoundException("File not found");
            })
        .body(SdsDownloadResult.class);
  }

  /**
   * Gets a resource backed by the SDS signed URL for a evidence document.
   *
   * <p>The resource opens the signed URL only when Spring writes it to the HTTP response, avoiding
   * buffering the document in this service.
   */
  public Resource getEvidenceFile(UUID folderId, UUID documentId, String originalFileName) {
    SdsDownloadResult response = getFile(folderId, evidenceFileName(documentId, originalFileName));
    String fileUrl = response == null ? null : response.fileUrl();
    if (fileUrl == null || fileUrl.isBlank()) {
      throw new ResourceNotFoundException("File not found");
    }
    try {
      return new UrlResource(fileUrl);
    } catch (MalformedURLException exception) {
      throw new IllegalStateException("SDS returned an invalid document URL", exception);
    }
  }

  /** Deletes an evidence document using the same exact filename suffix as upload and download. */
  public SdsDeleteResult deleteEvidenceFile(
      UUID folderId, UUID documentId, String originalFileName) {
    return deleteFiles(folderId, List.of(evidenceFileName(documentId, originalFileName)));
  }

  /** Attempts cleanup of one removed draft document without transport retries. */
  public SdsDeleteResult deleteDraftEvidenceFile(UUID applicationId, String fileId) {
    return requestFileDeletion(sdsDraftCleanupRestClient, applicationId, List.of(fileId));
  }

  /**
   * Delete files from the SDS service.
   *
   * @param applicationId the application ID
   * @param fileIds the list of file IDs to be deleted
   * @return per-file deletion results
   */
  public SdsDeleteResult deleteFiles(UUID applicationId, List<String> fileIds) {
    return requestFileDeletion(sdsRestClient, applicationId, fileIds);
  }

  private SdsDeleteResult requestFileDeletion(
      RestClient client, UUID applicationId, List<String> fileIds) {
    List<String> fileKeys =
        fileIds.stream().map(fileId -> buildFileKey(applicationId, fileId)).toList();

    Map<String, Integer> sdsResults =
        client
            .delete()
            .uri(
                uriBuilder -> {
                  UriBuilder deleteFilesUri = uriBuilder.path(DELETE_FILES_ENDPOINT);
                  fileKeys.forEach(key -> deleteFilesUri.queryParam(FILE_KEYS_PARAM, key));
                  return deleteFilesUri.build();
                })
            .retrieve()
            .body(new ParameterizedTypeReference<>() {});

    List<SdsDeleteResult.DocumentDeletion> results =
        sdsResults == null
            ? List.of()
            : fileIds.stream()
                .map(
                    fileId ->
                        new SdsDeleteResult.DocumentDeletion(
                            fileId, sdsResults.get(buildFileKey(applicationId, fileId))))
                .toList();

    return new SdsDeleteResult(results);
  }

  /**
   * Get the health status of the SDS service.
   *
   * @return the health response from SDS
   */
  public SdsHealthResponse getHealth() {
    return sdsRestClient
        .get()
        .uri(HEALTH_ENDPOINT)
        .accept(APPLICATION_JSON)
        .retrieve()
        .body(SdsHealthResponse.class);
  }

  private String buildFileKey(UUID applicationId, String documentId) {
    return applicationId.toString() + PATH_SEPARATOR + documentId;
  }

  private String evidenceFileName(UUID documentId, String originalFileName) {
    return DocumentFileSuffix.storageFileId(documentId, originalFileName);
  }

  private MultipartBodyBuilder buildMultipartBody(
      MultipartFile file, Map<String, String> bodyFields) {
    return buildMultipartBody(file, bodyFields, file.getOriginalFilename());
  }

  private MultipartBodyBuilder buildMultipartBody(
      MultipartFile file, Map<String, String> bodyFields, String fileName) {
    try {
      MultipartBodyBuilder builder = new MultipartBodyBuilder();
      builder
          .part("file", file.getResource())
          .filename(fileName)
          .contentType(APPLICATION_OCTET_STREAM);
      builder.part("body", objectMapper.writeValueAsString(bodyFields));
      return builder;
    } catch (JacksonException e) {
      throw new IllegalStateException("Unable to serialise SDS request body", e);
    }
  }
}

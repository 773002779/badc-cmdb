package com.acme.cmdb.quality.app;

/**
 * Payload of every task transition endpoint.
 *
 * @param assignee new assignee ({@code assign})
 * @param comment  free text recorded on the task and its event
 * @param passed   review outcome ({@code verify}): {@code true} moves the task
 *                 to {@code verified} and resolves the linked issue,
 *                 {@code false} sends it back to {@code open}
 */
public record TaskAction(String assignee, String comment, Boolean passed) {
}
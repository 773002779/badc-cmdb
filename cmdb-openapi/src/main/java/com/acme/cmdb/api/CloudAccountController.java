package com.acme.cmdb.api;

import com.acme.cmdb.api.dto.CloudAccountRequest;
import com.acme.cmdb.common.error.CmdbException;
import com.acme.cmdb.common.error.ErrorCode;
import com.acme.cmdb.discovery.app.CloudAccountService;
import com.acme.cmdb.discovery.app.CloudAccountSummary;
import com.acme.cmdb.discovery.app.ConnectionTestResult;
import com.acme.cmdb.discovery.app.ProviderCatalog;
import com.acme.cmdb.security.RequiresPermission;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * Cloud-account configuration (FR-DIS): provider catalogue, connection test and
 * save. The save endpoint only accepts a payload whose connection test passed,
 * because {@link CloudAccountService#create} verifies the short-lived test token.
 */
@RestController
@RequestMapping("/api/v1/discovery")
@RequiresPermission("discovery:read")
public class CloudAccountController {

    private final CloudAccountService accountService;
    private final ProviderCatalog catalog;

    public CloudAccountController(CloudAccountService accountService, ProviderCatalog catalog) {
        this.accountService = accountService;
        this.catalog = catalog;
    }

    @GetMapping("/providers")
    public List<ProviderCatalog.ProviderSpec> providers() {
        return catalog.all();
    }

    @GetMapping("/cloud-accounts")
    public List<CloudAccountSummary> accounts() {
        return accountService.list();
    }

    @PostMapping("/cloud-accounts/test")
    @RequiresPermission("discovery:write")
    public ConnectionTestResult test(@RequestBody CloudAccountRequest request) {
        return accountService.test(request.toCommand());
    }

    @PostMapping("/cloud-accounts")
    @RequiresPermission("discovery:write")
    @ResponseStatus(HttpStatus.CREATED)
    public CloudAccountSummary create(@RequestBody CloudAccountRequest request) {
        long id = accountService.create(request.toCommand());
        return find(id);
    }

    @PutMapping("/cloud-accounts/{id}")
    @RequiresPermission("discovery:write")
    public CloudAccountSummary update(@PathVariable long id,
                                      @RequestBody CloudAccountRequest request) {
        accountService.update(id, request.toCommand());
        return find(id);
    }

    @DeleteMapping("/cloud-accounts/{id}")
    @RequiresPermission("discovery:write")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable long id) {
        accountService.delete(id);
    }

    /** Re-runs the test against the stored credential and records the result. */
    @PostMapping("/cloud-accounts/{id}/test")
    @RequiresPermission("discovery:write")
    public ConnectionTestResult retest(@PathVariable long id) {
        return accountService.retest(id);
    }

    private CloudAccountSummary find(long id) {
        return accountService.list().stream().filter(account -> account.id() == id)
                .findFirst().orElseThrow(() -> new CmdbException(ErrorCode.NOT_FOUND,
                        "云账号不存在: " + id));
    }
}
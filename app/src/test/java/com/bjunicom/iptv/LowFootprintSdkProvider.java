package com.bjunicom.iptv;

import org.robolectric.internal.dependency.DependencyResolver;
import org.robolectric.pluginapi.Sdk;
import org.robolectric.plugins.DefaultSdkProvider;

import java.util.Collections;
import java.util.TreeMap;

import javax.annotation.Priority;
import javax.inject.Inject;

/**
 * Limits Robolectric's registered SDK set to API 21 (Android 5.0.2, ~61 MB)
 * so local unit tests do not also download Robolectric's max supported SDK (~156 MB)
 * as a separate compileSdk jar.
 */
@Priority(1)
public class LowFootprintSdkProvider extends DefaultSdkProvider {

    private static final int TEST_SDK_API_LEVEL = 21;

    @Inject
    public LowFootprintSdkProvider(DependencyResolver dependencyResolver) {
        super(dependencyResolver);
    }

    @Override
    protected void populateSdks(TreeMap<Integer, Sdk> knownSdks) {
        super.populateSdks(knownSdks);
        knownSdks.keySet().retainAll(Collections.singleton(TEST_SDK_API_LEVEL));
    }
}

package com.tomatolive.rider.service;

import com.tomatolive.config.TomatoLiveProperties;
import com.tomatolive.rider.repository.RiderRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class RiderOfflineSweepJobTest {

    @Mock
    private RiderRepository riderRepository;

    @Mock
    private RiderGeoService riderGeoService;

    @Mock
    private RiderLocationService riderLocationService;

    @Test
    void skipsScheduledSweepWhenWorkerDisabled() {
        TomatoLiveProperties props = new TomatoLiveProperties();
        props.getDispatch().setWorkerEnabled(false);

        RiderOfflineSweepJob job = new RiderOfflineSweepJob(
                riderRepository, riderGeoService, riderLocationService, props);

        job.sweepScheduledOfflineRiders();

        verify(riderRepository, never()).findAll();
    }

    @Test
    void runsScheduledSweepWhenWorkerEnabled() {
        TomatoLiveProperties props = new TomatoLiveProperties();
        props.getDispatch().setWorkerEnabled(true);

        RiderOfflineSweepJob job = new RiderOfflineSweepJob(
                riderRepository, riderGeoService, riderLocationService, props);

        job.sweepScheduledOfflineRiders();

        verify(riderRepository).findAll();
    }
}

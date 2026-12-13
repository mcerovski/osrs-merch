package com.osrsmerch.data.model;

import lombok.Value;

/** Averaged prices and traded volumes over one time window. Missing volumes are 0. */
@Value
public class VolumeWindow
{
	Double avgHighPrice;
	long highVolume;
	Double avgLowPrice;
	long lowVolume;
}

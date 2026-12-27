package org.nodocentral.tiler.config;

/**
 * Lo que rodea a la región para que no flote en el vacío.
 *
 * @param contextMaxZoom   hasta dónde se dibujan carreteras, ciudades, límites y agua de fuera de la región
 * @param landcoverMaxZoom hasta dónde se pinta la cobertura del suelo
 */
public record Backdrop(int contextMaxZoom, int landcoverMaxZoom) {}

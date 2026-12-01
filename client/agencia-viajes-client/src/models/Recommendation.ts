import { JsonObject, JsonProperty } from 'json2typescript';
import { Destination } from './Destination';
import type { HotelSearchItem, HotelSearchMode } from './HotelSearch';

export type RecommendationMode = 'AI';
export type SearchIntent = 'DESTINATIONS' | 'HOTELS' | 'MIXED' | 'COMPARISON';

export interface TravelComparison {
  type: 'DESTINATIONS' | 'HOTELS';
  summary: string;
  itemIds: string[];
}

@JsonObject("RecommendationSearchResponse")
export class RecommendationSearchResponse {
  @JsonProperty("destinations", [Destination])
  destinations: Destination[] = [];

  @JsonProperty("explanation", String, true)
  explanation: string = '';

  @JsonProperty("mode", String, true)
  mode: RecommendationMode = 'AI';

  @JsonProperty("detectedFilters", [String], true)
  detectedFilters: string[] = [];

  reasonsByDestination: Record<string, string> = {};

  @JsonProperty("limitations", [String], true)
  limitations: string[] = [];

  intent: SearchIntent = 'DESTINATIONS';
  hotels: HotelSearchItem[] = [];
  hotelMode?: HotelSearchMode;
  reasonsByHotel: Record<string, string> = {};
  comparison?: TravelComparison;
}

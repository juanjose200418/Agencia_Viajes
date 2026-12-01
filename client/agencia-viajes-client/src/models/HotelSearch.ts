export type HotelSearchMode = 'LIVE' | 'PARTIAL' | 'DEMO';

export interface HotelSearchRequest {
  destinationId: number;
  checkIn: string;
  checkOut: string;
  adults: number;
  childrenAges: number[];
  rooms: number;
  currency: string;
}

export interface Money {
  amount: number;
  currency: string;
}

export interface HotelOffer {
  provider: string;
  providerHotelId: string;
  available?: boolean;
  pricePerNight?: Money;
  totalPrice?: Money;
  redirectUrl?: string;
  cancellationPolicy?: string;
  rooms: number;
  live: boolean;
}

export interface HotelSearchItem {
  id: string;
  localHotelId?: number;
  name: string;
  location?: string;
  address?: string;
  description?: string;
  rating?: number;
  photos: string[];
  amenities: string[];
  offers: HotelOffer[];
  destinationId?: number;
}

export interface HotelSearchResponse {
  mode: HotelSearchMode;
  hotels: HotelSearchItem[];
  searchedAt: string;
  limitations: string[];
  unavailableProviders: string[];
}

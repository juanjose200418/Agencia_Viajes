import { AxiosError } from 'axios';
import api from './api';
import { RecommendationSearchResponse } from '../models/Recommendation';

interface ErrorResponse {
  message?: string;
}

class RecommendationService {
  static async search(query: string): Promise<RecommendationSearchResponse> {
    try {
      const response = await api.get<RecommendationSearchResponse>('/recommendations/search', {
        params: { query },
      });
      return response.data;
    } catch (error) {
      const axiosError = error as AxiosError<ErrorResponse | string>;
      const responseData = axiosError.response?.data;
      const detail = typeof responseData === 'string' ? responseData : responseData?.message;
      throw new Error(detail || 'No se pudo consultar el catálogo de recomendaciones.');
    }
  }
}

export default RecommendationService;
